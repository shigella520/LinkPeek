package io.github.shigella520.linkpeek.server.admin.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.shigella520.linkpeek.server.admin.model.AiProviderRecord;
import io.github.shigella520.linkpeek.server.admin.persistence.ShareSummaryMapper;
import io.github.shigella520.linkpeek.server.ai.AiTextPrompt;
import io.github.shigella520.linkpeek.server.ai.OpenAiCompatibleTextClient;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Share summary publishing against an in-process fake ParrotBox, through the admin API and a real database. */
@SpringBootTest
@DirtiesContext
@AutoConfigureMockMvc
class ShareSummaryPublishingTest {
    private static final Path TEST_DIR;
    private static final FakeParrotBox PARROTBOX;

    static {
        try {
            TEST_DIR = Files.createTempDirectory("linkpeek-publishing-test");
            PARROTBOX = new FakeParrotBox();
        } catch (IOException exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("linkpeek.cache-dir", () -> TEST_DIR.resolve("cache").toString());
        registry.add("linkpeek.stats-db-path", () -> TEST_DIR.resolve("stats.db").toString());
        registry.add("linkpeek.base-url", () -> "https://preview.example.com");
        registry.add("linkpeek.stats-admin-password", () -> "test-admin-password");
        registry.add("linkpeek.service-log-path", () -> TEST_DIR.resolve("service.log").toString());
        registry.add("logging.file.name", () -> TEST_DIR.resolve("spring-test.log").toString());
    }

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private ShareSummaryPublishService publishService;
    @Autowired
    private ShareSummaryMapper shareSummaryMapper;
    @Autowired
    private ShareSummaryService shareSummaryService;
    @Autowired
    private ParrotBoxConfigService parrotBoxConfigService;
    @Autowired
    private ParrotBoxClient parrotBoxClient;
    @Autowired
    private NotificationEventPublisher notificationEventPublisher;
    @Autowired
    @Qualifier("shareSummaryPublishExecutor")
    private ExecutorService publishExecutor;
    @Autowired
    private StubTextClient textClient;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @AfterAll
    static void stopFake() throws IOException {
        PARROTBOX.close();
        try (var paths = Files.walk(TEST_DIR)) {
            paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        awaitIdle();
        PARROTBOX.reset();
        textClient.text.set("# 本周分享\n\n- 第一条洞察");
        for (String table : List.of("share_summary_run", "share_summary_task", "stats_event", "stats_link", "provider_config",
                "ai_provider", "notification_delivery", "notification_task_channel", "notification_task", "notification_channel")) {
            jdbcTemplate.execute("DELETE FROM " + table);
        }
    }

    @Test
    void configEndpointsNeverReturnTheKeyAndAnEmptyKeyKeepsTheSavedOne() throws Exception {
        Cookie cookie = adminCookie();
        mockMvc.perform(get("/api/admin/share-summary/parrotbox-config")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/admin/share-summary/parrotbox-config").cookie(cookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.configured").value(false))
                .andExpect(jsonPath("$.autoPublish").value(true))
                .andExpect(jsonPath("$.apiKeyConfigured").value(false));

        mockMvc.perform(put("/api/admin/share-summary/parrotbox-config").cookie(cookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(configJson("http://192.168.31.75:8080/", FakeParrotBox.API_KEY, false, "水彩风格")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.baseUrl").value("http://192.168.31.75:8080"))
                .andExpect(jsonPath("$.apiKeyConfigured").value(true))
                .andExpect(jsonPath("$.autoPublish").value(false))
                .andExpect(jsonPath("$.imageStyle").value("水彩风格"))
                .andExpect(jsonPath("$.apiKey").doesNotExist())
                .andExpect(content().string(not(containsString(FakeParrotBox.API_KEY))));
        mockMvc.perform(put("/api/admin/share-summary/parrotbox-config").cookie(cookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(configJson("http://192.168.31.75:8080", "", true, "")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.apiKeyConfigured").value(true))
                .andExpect(jsonPath("$.configured").value(true));
        assertEquals(FakeParrotBox.API_KEY, parrotBoxConfigService.settings().apiKey());

        mockMvc.perform(get("/api/admin/share-summary/parrotbox-config").cookie(cookie))
                .andExpect(content().string(not(containsString(FakeParrotBox.API_KEY))));
        mockMvc.perform(get("/api/admin/provider-config").cookie(cookie))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString(FakeParrotBox.API_KEY))))
                .andExpect(content().string(not(containsString("parrotbox"))));
        mockMvc.perform(put("/api/admin/provider-config/parrotbox").cookie(cookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"values\":{\"api_key\":\"other\"}}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(put("/api/admin/share-summary/parrotbox-config").cookie(cookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(configJson("ftp://192.168.31.75", "", true, "")))
                .andExpect(status().isBadRequest());
        assertEquals(FakeParrotBox.API_KEY, parrotBoxConfigService.settings().apiKey());
        assertNoKeyInLog();
    }

    @Test
    void testConnectionReportsSuccessLatencyAndShortErrorsWithoutTheKey() throws Exception {
        Cookie cookie = adminCookie();
        configure(true);
        mockMvc.perform(post("/api/admin/share-summary/parrotbox-config/test").cookie(cookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.durationMs").isNumber());
        FakeParrotBox.Request listed = PARROTBOX.requests("GET", "/api/v1/pages").get(0);
        assertEquals("limit=1", listed.query());
        assertEquals("Bearer " + FakeParrotBox.API_KEY, listed.authorization());

        mockMvc.perform(post("/api/admin/share-summary/parrotbox-config/test").cookie(cookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(configJson("", "wrong-key", true, "")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value(containsString("API Key")))
                .andExpect(content().string(not(containsString("wrong-key"))));
        mockMvc.perform(post("/api/admin/share-summary/parrotbox-config/test").cookie(cookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(configJson("http://127.0.0.1:1", "", true, "")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value(containsString("ParrotBox")))
                .andExpect(content().string(not(containsString(FakeParrotBox.API_KEY))));
    }

    @Test
    void manualRunAutoPublishesCreatesThePageAndPollsUntilReady() throws Exception {
        Cookie cookie = adminCookie();
        configure(true);
        long readyTaskId = notificationTask("分享页通知", "SHARE_SUMMARY_PAGE_READY",
                "{\"periodTypes\":[\"DAILY\"],\"triggerTypes\":[\"MANUAL\"]}",
                "{{run.taskName}} #{{run.id}} {{page.title}} {{page.url}} 封面 {{page.coverStatus}} {{page.coverUrl}} 朗读 {{page.narrationStatus}} {{page.narrationUrl}}");
        notificationTask("仅定时", "SHARE_SUMMARY_PAGE_READY", "{\"triggerTypes\":[\"SCHEDULED\"]}", "{{page.url}}");
        long taskId = summaryTaskWithLinks();

        mockMvc.perform(post("/api/admin/share-summary/tasks/{taskId}/run", taskId).cookie(cookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.pageStatus").value("PUBLISHING"));
        long runId = jdbcTemplate.queryForObject("SELECT id FROM share_summary_run", Long.class);
        awaitPageStatus(runId, "READY");
        awaitIdle();

        JsonNode created = PARROTBOX.requests("POST", "/api/v1/pages").get(0).json();
        String title = created.path("title").asText();
        assertTrue(title.startsWith("LinkPeek - ") && title.endsWith("日报"), title);
        assertEquals("# 本周分享\n\n- 第一条洞察", created.path("markdown").asText());
        assertTrue(created.path("subtitle").asText().endsWith(" · 1 条链接"), created.path("subtitle").asText());
        assertTrue(created.path("subtitle").asText().contains(" 至 "));
        assertEquals("LinkPeek", created.path("source_name").asText());
        assertEquals("报纸风格", created.path("image_style").asText());
        assertEquals(0, created.path("wait_seconds").asInt());
        assertEquals(List.of("wait_seconds=150"), PARROTBOX.requests("GET", "/api/v1/pages/").stream().map(FakeParrotBox.Request::query).toList());

        Map<String, Object> row = jdbcTemplate.queryForMap("SELECT * FROM share_summary_run WHERE id = ?", runId);
        String pageId = (String) row.get("parrotbox_page_id");
        assertEquals(PARROTBOX.baseUrl() + "/p/" + pageId, row.get("parrotbox_page_url"));
        assertEquals("READY", row.get("cover_status"));
        assertEquals(PARROTBOX.baseUrl() + "/p/" + pageId + "/cover.png?v=1", row.get("cover_url"));
        assertEquals("READY", row.get("narration_status"));
        assertNull(row.get("publish_error"));
        assertTrue(((Number) row.get("publish_settled_at")).longValue() >= ((Number) row.get("publish_requested_at")).longValue());

        List<Map<String, Object>> deliveries = deliveries("SHARE_SUMMARY_PAGE_READY");
        assertEquals(1, deliveries.size());
        assertEquals(readyTaskId, ((Number) deliveries.get(0).get("notification_task_id")).longValue());
        assertEquals("每日总结 #" + runId + " " + title + " " + PARROTBOX.baseUrl() + "/p/" + pageId + " 封面 READY "
                + PARROTBOX.baseUrl() + "/p/" + pageId + "/cover.png?v=1 朗读 READY " + PARROTBOX.baseUrl() + "/p/" + pageId + "/audio.mp3?v=1",
                deliveries.get(0).get("request_body"));
        assertEquals(0, deliveries("SHARE_SUMMARY_PAGE_FAILED").size());

        mockMvc.perform(get("/api/admin/share-summary/runs/{runId}", runId).cookie(cookie))
                .andExpect(jsonPath("$.pageStatus").value("READY"))
                .andExpect(jsonPath("$.pageUrl").value(PARROTBOX.baseUrl() + "/p/" + pageId))
                .andExpect(jsonPath("$.shareTitle").value(title));
        mockMvc.perform(post("/api/admin/share-summary/runs/{runId}/publish", runId).cookie(cookie))
                .andExpect(status().isConflict());
        assertNoKeyInLog();
    }

    @Test
    void autoPublishOffLeavesTheRunUnpublishedUntilPublishedManually() throws Exception {
        Cookie cookie = adminCookie();
        configure(false);
        long taskId = summaryTaskWithLinks();
        mockMvc.perform(post("/api/admin/share-summary/tasks/{taskId}/run", taskId).cookie(cookie))
                .andExpect(jsonPath("$.pageStatus").value("NOT_PUBLISHED"));
        long runId = jdbcTemplate.queryForObject("SELECT id FROM share_summary_run", Long.class);
        assertEquals(0, PARROTBOX.requests.size());

        mockMvc.perform(post("/api/admin/share-summary/runs/{runId}/publish", runId).cookie(cookie))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.pageStatus").value("PUBLISHING"));
        awaitPageStatus(runId, "READY");
    }

    @Test
    void narrationFailureSettlesPartialAndStillReportsThePageReady() throws Exception {
        configure(true);
        subscribeToPageEvents();
        PARROTBOX.narrationOutcome = "failed";
        long runId = insertRun();

        publishService.publish(runId);
        awaitPageStatus(runId, "PARTIAL");
        awaitIdle();

        assertEquals("FAILED", run(runId).get("narration_status"));
        assertEquals("朗读生成失败：TTS provider returned HTTP 500", run(runId).get("publish_error"));
        assertEquals(1, deliveries("SHARE_SUMMARY_PAGE_READY").size());
        assertEquals(0, deliveries("SHARE_SUMMARY_PAGE_FAILED").size());
    }

    @Test
    void createErrorSettlesFailedWithoutAPage() throws Exception {
        configure(true);
        notificationTask("失败通知", "SHARE_SUMMARY_PAGE_FAILED", null, "{{page.status}} {{error.type}} {{error.message}} [{{page.url}}]");
        PARROTBOX.createStatus = 500;
        long runId = insertRun();

        publishService.publish(runId);
        awaitPageStatus(runId, "FAILED");
        awaitIdle();

        assertNull(run(runId).get("parrotbox_page_id"));
        assertEquals("创建分享页失败：ParrotBox 返回 HTTP 500：Unexpected server error.", run(runId).get("publish_error"));
        List<Map<String, Object>> failed = deliveries("SHARE_SUMMARY_PAGE_FAILED");
        assertEquals(1, failed.size());
        assertEquals("FAILED ParrotBoxHttpError 创建分享页失败：ParrotBox 返回 HTTP 500：Unexpected server error. []", failed.get(0).get("request_body"));

        // A failed publish can be retried and then succeeds.
        PARROTBOX.createStatus = 201;
        publishService.publish(runId);
        awaitPageStatus(runId, "READY");
    }

    @Test
    void coverFailureWithoutNarrationSettlesFailed() throws Exception {
        configure(true);
        subscribeToPageEvents();
        PARROTBOX.coverOutcome = "failed";
        PARROTBOX.narrationOutcome = "skipped";
        long runId = insertRun();

        publishService.publish(runId);
        awaitPageStatus(runId, "FAILED");
        awaitIdle();

        assertEquals("FAILED", run(runId).get("cover_status"));
        assertEquals("SKIPPED", run(runId).get("narration_status"));
        assertEquals("封面生成失败：Image provider returned HTTP 500", run(runId).get("publish_error"));
        assertEquals(1, deliveries("SHARE_SUMMARY_PAGE_FAILED").size());
        assertEquals(0, deliveries("SHARE_SUMMARY_PAGE_READY").size());
    }

    @Test
    void startupResumesPollingAndFailsOperationsThatCannotBeResumed() throws Exception {
        configure(true);
        subscribeToPageEvents();
        FakeParrotBox.Page page = PARROTBOX.addPage();
        long polling = insertRun();
        jdbcTemplate.update("""
                UPDATE share_summary_run SET page_status = 'PUBLISHING', parrotbox_page_id = ?, parrotbox_page_url = ?,
                    cover_status = 'PENDING', narration_status = 'PENDING', publish_requested_at = ?
                WHERE id = ?
                """, page.id, PARROTBOX.baseUrl() + "/p/" + page.id, System.currentTimeMillis(), polling);
        long creating = insertRun();
        jdbcTemplate.update("UPDATE share_summary_run SET page_status = 'PUBLISHING', publish_requested_at = ? WHERE id = ?",
                System.currentTimeMillis(), creating);
        long rewriting = insertRun();
        jdbcTemplate.update("UPDATE share_summary_run SET regeneration_status = 'RUNNING' WHERE id = ?", rewriting);

        publishService.resumeInterrupted();
        awaitPageStatus(polling, "READY");
        awaitPageStatus(creating, "FAILED");
        awaitIdle();

        assertEquals(page.id, run(polling).get("parrotbox_page_id"));
        assertTrue(((String) run(creating).get("publish_error")).contains("服务重启"));
        assertEquals("FAILED", run(rewriting).get("regeneration_status"));
        assertEquals(0, PARROTBOX.requests("POST", "/api/v1/pages").size());
        assertEquals(1, deliveries("SHARE_SUMMARY_PAGE_READY").size());
        assertEquals(1, deliveries("SHARE_SUMMARY_PAGE_FAILED").size());
    }

    @Test
    void regeneratingCoverAndNarrationKeepsTheLinkAndPollsAgain() throws Exception {
        Cookie cookie = adminCookie();
        configure(true);
        subscribeToPageEvents();
        long runId = publishedRun();
        String pageUrl = (String) run(runId).get("parrotbox_page_url");

        mockMvc.perform(post("/api/admin/share-summary/runs/{runId}/cover/regenerate", runId).cookie(cookie))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.pageStatus").value("PUBLISHING"))
                .andExpect(jsonPath("$.coverStatus").value("PENDING"))
                .andExpect(jsonPath("$.pageUrl").value(pageUrl));
        awaitPageStatus(runId, "READY");
        awaitIdle();
        assertEquals("{\"cover\":true,\"narration\":false}", PARROTBOX.requests("POST", "/api/v1/pages/").get(0).body());
        assertTrue(((String) run(runId).get("cover_url")).endsWith("cover.png?v=2"));

        mockMvc.perform(post("/api/admin/share-summary/runs/{runId}/narration/regenerate", runId).cookie(cookie))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.narrationStatus").value("PENDING"));
        awaitPageStatus(runId, "READY");
        awaitIdle();
        assertEquals("{\"cover\":false,\"narration\":true}", PARROTBOX.requests("POST", "/api/v1/pages/").get(1).body());
        assertTrue(((String) run(runId).get("narration_url")).endsWith("audio.mp3?v=2"));
        assertEquals(pageUrl, run(runId).get("parrotbox_page_url"));
        assertEquals(0, PARROTBOX.requests("POST", "/api/v1/pages").stream().filter(r -> r.path().equals("/api/v1/pages")).count());
        assertEquals(3, deliveries("SHARE_SUMMARY_PAGE_READY").size());

        PARROTBOX.pages.get((String) run(runId).get("parrotbox_page_id")).revoked = true;
        mockMvc.perform(post("/api/admin/share-summary/runs/{runId}/cover/regenerate", runId).cookie(cookie))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.message").value("请求重新生成失败：ParrotBox 返回 HTTP 409：Revoked pages cannot be regenerated."));
        assertEquals("READY", run(runId).get("page_status"));
        assertFalse(publishService.busy(runId));
    }

    @Test
    void regeneratingEverythingRewritesTheReportAndSwitchesToANewPage() throws Exception {
        Cookie cookie = adminCookie();
        configure(true);
        long runId = publishedRun();
        String oldPageId = (String) run(runId).get("parrotbox_page_id");
        textClient.text.set("# 重写后的报告");

        mockMvc.perform(post("/api/admin/share-summary/runs/{runId}/regenerate", runId).cookie(cookie)
                        .header("Idempotency-Key", "request-1"))
                .andExpect(status().isAccepted());
        awaitCondition(() -> "SUCCESS".equals(run(runId).get("regeneration_status")) && "READY".equals(run(runId).get("page_status")));
        awaitIdle();

        String newPageId = (String) run(runId).get("parrotbox_page_id");
        assertNotEquals(oldPageId, newPageId);
        assertEquals("# 重写后的报告", run(runId).get("report"));
        assertTrue(PARROTBOX.pages.containsKey(oldPageId), "old page stays on ParrotBox");
        assertEquals(0, PARROTBOX.requests("DELETE", "/api/v1/pages/").size());
        assertEquals("# 重写后的报告", PARROTBOX.requests("POST", "/api/v1/pages").stream()
                .filter(r -> r.path().equals("/api/v1/pages")).reduce((a, b) -> b).orElseThrow().json().path("markdown").asText());

        mockMvc.perform(post("/api/admin/share-summary/runs/{runId}/regenerate", runId).cookie(cookie)
                        .header("Idempotency-Key", "request-1"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.parrotboxPageId").doesNotExist())
                .andExpect(jsonPath("$.pageId").value(newPageId));
        awaitIdle();
        assertEquals(1, PARROTBOX.requests("POST", "/api/v1/pages").stream().filter(r -> r.path().equals("/api/v1/pages")).count());

        // A failed rewrite keeps the current report and page.
        textClient.fail.set(true);
        mockMvc.perform(post("/api/admin/share-summary/runs/{runId}/regenerate", runId).cookie(cookie)
                        .header("Idempotency-Key", "request-2"))
                .andExpect(status().isAccepted());
        awaitCondition(() -> "FAILED".equals(run(runId).get("regeneration_status")));
        awaitIdle();
        assertEquals("# 重写后的报告", run(runId).get("report"));
        assertEquals(newPageId, run(runId).get("parrotbox_page_id"));
        assertEquals("READY", run(runId).get("page_status"));
    }

    @Test
    void operationsOnARunThatIsPublishingAreRejected() throws Exception {
        Cookie cookie = adminCookie();
        configure(true);
        subscribeToPageEvents();
        long runId = insertRun();
        CountDownLatch gate = new CountDownLatch(1);
        PARROTBOX.getGate = gate;
        try {
            publishService.publish(runId);
            awaitCondition(() -> PARROTBOX.requests("GET", "/api/v1/pages/").size() == 1);
            assertTrue(publishService.busy(runId));
            mockMvc.perform(post("/api/admin/share-summary/runs/{runId}/publish", runId).cookie(cookie))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.message").value(containsString("已发布")));
            mockMvc.perform(post("/api/admin/share-summary/runs/{runId}/cover/regenerate", runId).cookie(cookie))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.message").value("分享页正在发布或生成，请稍后再试。"));
            mockMvc.perform(post("/api/admin/share-summary/runs/{runId}/regenerate", runId).cookie(cookie)
                            .header("Idempotency-Key", "while-busy"))
                    .andExpect(status().isConflict());
            mockMvc.perform(delete("/api/admin/share-summary/runs/{runId}", runId).cookie(cookie))
                    .andExpect(status().isConflict());
        } finally {
            gate.countDown();
        }
        awaitPageStatus(runId, "READY");
        awaitIdle();
        assertEquals(1, PARROTBOX.requests("POST", "/api/v1/pages").size());
        assertEquals(0, PARROTBOX.requests("POST", "/api/v1/pages/").size());
        assertNull(run(runId).get("regeneration_status"));
        assertEquals(1, deliveries("SHARE_SUMMARY_PAGE_READY").size());
    }

    @Test
    void deletingAReportDeletesItsPageBestEffort() throws Exception {
        Cookie cookie = adminCookie();
        configure(true);
        long runId = publishedRun();
        String pageId = (String) run(runId).get("parrotbox_page_id");

        mockMvc.perform(delete("/api/admin/share-summary/runs/{runId}", runId).cookie(cookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deleted").value(1))
                .andExpect(jsonPath("$.pageDeleted").value(true));
        assertEquals("/api/v1/pages/" + pageId, PARROTBOX.requests("DELETE", "/api/v1/pages/").get(0).path());
        assertFalse(PARROTBOX.pages.containsKey(pageId));

        long failing = publishedRun();
        PARROTBOX.deleteStatus = 500;
        mockMvc.perform(delete("/api/admin/share-summary/runs/{runId}", failing).cookie(cookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deleted").value(1))
                .andExpect(jsonPath("$.pageDeleted").value(false));
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM share_summary_run", Integer.class));
    }

    @Test
    void pagesThatDoNotSettleBeforeTheDeadlineFailWithATimeout() throws Exception {
        configure(true);
        notificationTask("失败通知", "SHARE_SUMMARY_PAGE_FAILED", null, "{{error.type}}");
        PARROTBOX.pollsBeforeSettled = Integer.MAX_VALUE;
        ShareSummaryPublishService shortDeadline = new ShareSummaryPublishService(shareSummaryMapper, shareSummaryService,
                parrotBoxConfigService, parrotBoxClient, notificationEventPublisher, publishExecutor, Clock.systemDefaultZone(),
                Duration.ofSeconds(1), Duration.ofMillis(1500), Duration.ofMillis(50));
        long runId = insertRun();

        shortDeadline.publish(runId);
        awaitPageStatus(runId, "FAILED");
        awaitCondition(() -> !shortDeadline.busy(runId));

        assertEquals("PENDING", run(runId).get("cover_status"));
        assertTrue(((String) run(runId).get("publish_error")).startsWith("等待 ParrotBox 生成超时："), (String) run(runId).get("publish_error"));
        assertTrue(PARROTBOX.requests("GET", "/api/v1/pages/").size() >= 1);
        assertEquals(List.of("PublishTimeout"), deliveries("SHARE_SUMMARY_PAGE_FAILED").stream().map(row -> row.get("request_body")).toList());
    }

    // --- helpers ---

    private void configure(boolean autoPublish) {
        parrotBoxConfigService.save(new ParrotBoxConfigService.ConfigRequest(PARROTBOX.baseUrl(), FakeParrotBox.API_KEY, autoPublish, "报纸风格"));
    }

    private String configJson(String baseUrl, String apiKey, boolean autoPublish, String imageStyle) throws Exception {
        return objectMapper.writeValueAsString(Map.of("baseUrl", baseUrl, "apiKey", apiKey, "autoPublish", autoPublish, "imageStyle", imageStyle));
    }

    private long summaryTaskWithLinks() {
        long now = System.currentTimeMillis();
        jdbcTemplate.update(
                "INSERT INTO ai_provider (name, enabled, sort_order, base_url, api_kind, model, effort, api_key, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                "local", 1, 1, "https://api.example.com/v1", "RESPONSES", "test-model", "low", "test-key", now);
        jdbcTemplate.update("""
                INSERT INTO share_summary_task (name, enabled, period_type, period_selection_mode, run_time, prompt, max_links, min_links, created_at, updated_at)
                VALUES ('每日总结', 0, 'DAILY', 'CURRENT', '09:00', '总结', 100, 1, ?, ?)
                """, now, now);
        long start = LocalDate.now(ZoneId.systemDefault()).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
        long seenAt = Math.min(now - 1, start + 1);
        jdbcTemplate.update("INSERT INTO stats_link (preview_key, provider_id, canonical_url, title, site_name, first_seen_at, last_seen_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
                "key-a", "stub", "https://example.com/a", "标题 A", "Example", seenAt, seenAt);
        jdbcTemplate.update("""
                INSERT INTO stats_event (occurred_at, event_type, preview_key, provider_id, http_status, cache_hit, duration_ms, client_type)
                VALUES (?, 'PREVIEW_CREATED', 'key-a', 'stub', 200, 0, 10, 'CRAWLER')
                """, seenAt);
        return jdbcTemplate.queryForObject("SELECT id FROM share_summary_task", Long.class);
    }

    /** A successful report run that has not been published. */
    private long insertRun() {
        long now = System.currentTimeMillis();
        if (jdbcTemplate.queryForObject("SELECT COUNT(*) FROM share_summary_task", Integer.class) == 0) {
            jdbcTemplate.update("""
                    INSERT INTO share_summary_task (id, name, enabled, period_type, period_selection_mode, run_time, prompt, max_links, min_links, created_at, updated_at)
                    VALUES (7, '周报', 0, 'WEEKLY', 'PREVIOUS', '09:00', '总结', 100, 1, ?, ?)
                    """, now, now);
            jdbcTemplate.update(
                    "INSERT INTO ai_provider (name, enabled, sort_order, base_url, api_kind, model, effort, api_key, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    "local", 1, 1, "https://api.example.com/v1", "RESPONSES", "test-model", "low", "test-key", now);
            jdbcTemplate.update("INSERT INTO stats_link (preview_key, provider_id, canonical_url, title, site_name, first_seen_at, last_seen_at) VALUES ('key-w', 'stub', 'https://example.com/w', '标题 W', 'Example', 1500, 1500)");
            jdbcTemplate.update("INSERT INTO stats_event (occurred_at, event_type, preview_key, provider_id, http_status, cache_hit, duration_ms, client_type) VALUES (1500, 'PREVIEW_CREATED', 'key-w', 'stub', 200, 0, 10, 'CRAWLER')");
        }
        jdbcTemplate.update("""
                INSERT INTO share_summary_run (task_id, task_name, trigger_type, period_type, window_start, window_end, status,
                    link_count, unique_link_count, input_link_count, prompt_snapshot, report, started_at, finished_at)
                VALUES (7, '周报', 'SCHEDULED', 'WEEKLY', 1000, 2000, 'SUCCESS', 3, 2, 2, '总结', '# 周报正文', ?, ?)
                """, now, now);
        return jdbcTemplate.queryForObject("SELECT MAX(id) FROM share_summary_run", Long.class);
    }

    private long publishedRun() throws Exception {
        long runId = insertRun();
        publishService.publish(runId);
        awaitPageStatus(runId, "READY");
        awaitIdle();
        PARROTBOX.requests.clear();
        return runId;
    }

    private long notificationTask(String name, String eventType, String filters, String template) {
        long now = System.currentTimeMillis();
        Integer channels = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM notification_channel", Integer.class);
        if (channels == 0) {
            jdbcTemplate.update("""
                    INSERT INTO notification_channel (name, enabled, type, method, url, body_template, timeout_seconds, created_at, updated_at)
                    VALUES ('loopback', 1, 'WEBHOOK', 'POST', 'http://127.0.0.1/hook', '{{message.body}}', 1, ?, ?)
                    """, now, now);
        }
        jdbcTemplate.update("""
                INSERT INTO notification_task (name, enabled, event_type, filters_json, template_json, created_at, updated_at)
                VALUES (?, 1, ?, ?, ?, ?, ?)
                """, name, eventType, filters, template, now, now);
        long taskId = jdbcTemplate.queryForObject("SELECT MAX(id) FROM notification_task", Long.class);
        jdbcTemplate.update("INSERT INTO notification_task_channel (task_id, channel_id) SELECT ?, MIN(id) FROM notification_channel", taskId);
        return taskId;
    }

    private void subscribeToPageEvents() {
        notificationTask("分享页已生成", "SHARE_SUMMARY_PAGE_READY", null, "{{page.url}}");
        notificationTask("分享页生成失败", "SHARE_SUMMARY_PAGE_FAILED", null, "{{error.message}}");
    }

    private List<Map<String, Object>> deliveries(String eventType) {
        return jdbcTemplate.queryForList("SELECT * FROM notification_delivery WHERE event_type = ? ORDER BY id", eventType);
    }

    private Map<String, Object> run(long runId) {
        return jdbcTemplate.queryForMap("SELECT * FROM share_summary_run WHERE id = ?", runId);
    }

    private void awaitPageStatus(long runId, String expected) throws InterruptedException {
        awaitCondition(() -> expected.equals(run(runId).get("page_status")));
    }

    private void awaitCondition(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(20);
        }
        fail("Condition was not met in time.");
    }

    /** Waits until no publish job holds a run, so assertions see settled state and notifications. */
    private void awaitIdle() throws InterruptedException {
        awaitCondition(() -> jdbcTemplate.queryForList("SELECT id FROM share_summary_run", Long.class).stream().noneMatch(publishService::busy));
    }

    private void assertNoKeyInLog() throws IOException {
        Path log = TEST_DIR.resolve("spring-test.log");
        if (Files.exists(log)) {
            assertFalse(Files.readString(log).contains(FakeParrotBox.API_KEY), "API key must not be logged");
        }
    }

    private Cookie adminCookie() throws Exception {
        return mockMvc.perform(post("/api/admin/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"password\":\"test-admin-password\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getCookie("LINKPEEK_ADMIN_SESSION");
    }

    @TestConfiguration
    static class StubTextClientConfiguration {
        @Bean
        @Primary
        StubTextClient stubTextClient() {
            return new StubTextClient();
        }
    }

    static final class StubTextClient extends OpenAiCompatibleTextClient {
        final AtomicReference<String> text = new AtomicReference<>("");
        final java.util.concurrent.atomic.AtomicBoolean fail = new java.util.concurrent.atomic.AtomicBoolean();

        StubTextClient() {
            super(null, null);
        }

        @Override
        public TextResult generateTextResult(AiProviderRecord provider, AiTextPrompt prompt) throws IOException {
            if (fail.getAndSet(false)) {
                throw new IOException("AI provider unavailable");
            }
            return new TextResult(Optional.ofNullable(text.get()), 21, new TokenUsage(100L, 20L));
        }
    }
}
