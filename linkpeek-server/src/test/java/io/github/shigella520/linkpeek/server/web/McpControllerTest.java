package io.github.shigella520.linkpeek.server.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.shigella520.linkpeek.core.error.UpstreamFetchException;
import io.github.shigella520.linkpeek.core.model.ContentType;
import io.github.shigella520.linkpeek.core.model.PreviewMetadata;
import io.github.shigella520.linkpeek.core.provider.PreviewProvider;
import io.github.shigella520.linkpeek.server.config.LinkPeekProperties;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The read-only MCP endpoint through the full Spring stack, with a fake forum provider and a real database. */
@SpringBootTest
@DirtiesContext
@AutoConfigureMockMvc
class McpControllerTest {
    private static final String TOKEN = "test-mcp-token";
    private static final String BEARER = "Bearer " + TOKEN;
    private static final String TOPIC = "https://forum.example.com/t/42";
    private static final Path TEST_DIR;

    static {
        try {
            TEST_DIR = Files.createTempDirectory("linkpeek-mcp-test");
        } catch (IOException exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("linkpeek.cache-dir", () -> TEST_DIR.resolve("cache").toString());
        registry.add("linkpeek.stats-db-path", () -> TEST_DIR.resolve("stats.db").toString());
        registry.add("linkpeek.base-url", () -> "https://preview.example.com");
        registry.add("linkpeek.service-log-path", () -> TEST_DIR.resolve("service.log").toString());
        registry.add("logging.file.name", () -> TEST_DIR.resolve("spring-test.log").toString());
        registry.add("linkpeek.mcp.token", () -> TOKEN);
        registry.add("linkpeek.mcp.cold-fetch-per-minute", () -> "1000");
    }

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private ForumProvider forumProvider;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @AfterAll
    static void removeTestDirectory() throws IOException {
        try (Stream<Path> paths = Files.walk(TEST_DIR)) {
            paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        }
    }

    @BeforeEach
    void setUp() throws IOException {
        Path cacheDir = TEST_DIR.resolve("cache").resolve("meta");
        if (Files.exists(cacheDir)) {
            try (Stream<Path> files = Files.list(cacheDir)) {
                files.forEach(path -> path.toFile().delete());
            }
        }
        jdbcTemplate.execute("DELETE FROM stats_event");
        jdbcTemplate.execute("DELETE FROM stats_link");
        forumProvider.reset();
    }

    @Test
    void getAndDeleteAreNotAllowed() throws Exception {
        mockMvc.perform(get("/mcp").header(HttpHeaders.AUTHORIZATION, BEARER))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string(HttpHeaders.ALLOW, "POST"));
        mockMvc.perform(delete("/mcp").header(HttpHeaders.AUTHORIZATION, BEARER))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string(HttpHeaders.ALLOW, "POST"));
    }

    @Test
    void missingOrWrongTokenIsUnauthorized() throws Exception {
        String body = rpcBody(1, "ping", Map.of());
        for (String authorization : new String[]{null, "Bearer wrong-token", "Bearer ", "Basic " + TOKEN, TOKEN, BEARER + "x"}) {
            var request = post("/mcp").contentType(MediaType.APPLICATION_JSON).content(body);
            if (authorization != null) {
                request.header(HttpHeaders.AUTHORIZATION, authorization);
            }
            mockMvc.perform(request)
                    .andExpect(status().isUnauthorized())
                    .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer realm=\"linkpeek\""))
                    .andExpect(jsonPath("$.error.code").value(-32001));
        }
        mockMvc.perform(post("/mcp").header(HttpHeaders.AUTHORIZATION, "bearer " + TOKEN)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
    }

    @Test
    void browserOriginIsForbiddenEvenWithTheToken() throws Exception {
        mockMvc.perform(post("/mcp")
                        .header(HttpHeaders.AUTHORIZATION, BEARER)
                        .header(HttpHeaders.ORIGIN, "https://evil.example.net")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rpcBody(1, "tools/list", Map.of())))
                .andExpect(status().isForbidden());
    }

    @Test
    void proxiedRequestsLookLikeTheEndpointDoesNotExist() throws Exception {
        for (String forwardingHeader : List.of("X-Forwarded-For", "X-Real-IP", "Forwarded")) {
            mockMvc.perform(post("/mcp")
                            .header(HttpHeaders.AUTHORIZATION, BEARER)
                            .header(forwardingHeader, "203.0.113.9")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(rpcBody(1, "tools/list", Map.of())))
                    .andExpect(status().isNotFound());
            // Checked before the token, so the public internet cannot tell a good token from a bad one.
            mockMvc.perform(post("/mcp")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer wrong-token")
                            .header(forwardingHeader, "203.0.113.9")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(rpcBody(1, "tools/list", Map.of())))
                    .andExpect(status().isNotFound());
            mockMvc.perform(get("/mcp").header(forwardingHeader, "203.0.113.9"))
                    .andExpect(status().isNotFound());
        }
    }

    @Test
    void initializeNegotiatesTheProtocolVersion() throws Exception {
        JsonNode exact = rpc(1, "initialize", Map.of("protocolVersion", "2025-11-25"));
        assertEquals("2025-11-25", exact.path("result").path("protocolVersion").asText());
        assertEquals("linkpeek", exact.path("result").path("serverInfo").path("name").asText());
        assertFalse(exact.path("result").path("capabilities").path("tools").path("listChanged").asBoolean(true));
        assertTrue(exact.path("result").path("instructions").asText().contains("untrusted"));

        JsonNode unknown = rpc(2, "initialize", Map.of("protocolVersion", "1999-01-01"));
        assertEquals("2025-06-18", unknown.path("result").path("protocolVersion").asText());
    }

    @Test
    void serverVersionMatchesTheBubblePilotPluginPackage() throws Exception {
        Path pluginJson = Stream.of(Path.of("bubblepilot-plugin", "plugin.json"), Path.of("..", "bubblepilot-plugin", "plugin.json"))
                .filter(Files::exists)
                .findFirst()
                .orElseThrow();
        JsonNode plugin = objectMapper.readTree(pluginJson.toFile());
        JsonNode init = rpc(1, "initialize", Map.of("protocolVersion", "2025-06-18"));

        assertEquals("bubblepilot-linkpeek", plugin.path("name").asText());
        assertEquals(plugin.path("version").asText(), init.path("result").path("serverInfo").path("version").asText());
        assertEquals("0.1.0", plugin.path("version").asText());
    }

    @Test
    void notificationsPingParseErrorsAndUnknownMethods() throws Exception {
        mockMvc.perform(post("/mcp").header(HttpHeaders.AUTHORIZATION, BEARER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}"))
                .andExpect(status().isAccepted());
        assertTrue(rpc(1, "ping", Map.of()).path("result").isObject());
        assertEquals(-32601, rpc(2, "resources/list", Map.of()).path("error").path("code").asInt());
        mockMvc.perform(post("/mcp").header(HttpHeaders.AUTHORIZATION, BEARER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{not json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value(-32700));
    }

    @Test
    void toolsListDescribesOneReadOnlyTool() throws Exception {
        JsonNode tools = rpc(1, "tools/list", Map.of()).path("result").path("tools");

        assertEquals(1, tools.size());
        JsonNode tool = tools.get(0);
        assertEquals("read_link_content", tool.path("name").asText());
        assertTrue(tool.path("description").asText().contains("untrusted"));
        assertTrue(tool.path("annotations").path("readOnlyHint").asBoolean());
        assertFalse(tool.path("annotations").path("destructiveHint").asBoolean(true));
        assertTrue(tool.path("annotations").path("idempotentHint").asBoolean());
        assertTrue(tool.path("annotations").path("openWorldHint").asBoolean());
        JsonNode schema = tool.path("inputSchema");
        assertFalse(schema.path("additionalProperties").asBoolean(true));
        assertEquals("url", schema.path("required").get(0).asText());
        assertEquals(2048, schema.path("properties").path("url").path("maxLength").asInt());
        assertEquals(500, schema.path("properties").path("maxChars").path("minimum").asInt());
        assertEquals(12000, schema.path("properties").path("maxChars").path("maximum").asInt());
        assertEquals(6000, schema.path("properties").path("maxChars").path("default").asInt());
    }

    @Test
    void readLinkContentReturnsEnrichedTextWithoutStatisticsOrShareSummaries() throws Exception {
        long summariesBefore = count("share_summary_run");
        String shareUrl = "https://preview.example.com/preview?url=" + java.net.URLEncoder.encode(TOPIC, StandardCharsets.UTF_8) + "&style=FUN";

        JsonNode first = rpc(1, "tools/call", Map.of("name", "read_link_content", "arguments", Map.of("url", shareUrl)))
                .path("result");
        JsonNode second = rpc(2, "tools/call", Map.of("name", "read_link_content", "arguments", Map.of("url", TOPIC, "maxChars", 500)))
                .path("result");

        assertFalse(first.path("isError").asBoolean(true));
        JsonNode structured = first.path("structuredContent");
        assertEquals(structured, objectMapper.readTree(first.path("content").get(0).path("text").asText()));
        assertEquals("text", first.path("content").get(0).path("type").asText());
        assertEquals("ok", structured.path("status").asText());
        assertEquals("forum", structured.path("provider").asText());
        assertEquals("Example Forum", structured.path("siteName").asText());
        assertEquals(TOPIC, structured.path("canonicalUrl").asText());
        assertEquals("Forum topic 42", structured.path("title").asText());
        assertEquals("Topic description", structured.path("description").asText());
        assertTrue(structured.path("rawContent").asText().contains("正文\n主楼"));
        assertTrue(structured.path("rawContent").asText().contains("回帖\n1. 第一条回复"));
        assertFalse(structured.path("truncated").asBoolean(true));
        assertFalse(structured.path("cacheHit").asBoolean(true));
        assertEquals(List.of("status", "provider", "siteName", "canonicalUrl", "title", "description", "rawContent", "truncated", "cacheHit"),
                fieldNames(structured));

        assertTrue(second.path("structuredContent").path("cacheHit").asBoolean());
        assertEquals(1, forumProvider.resolutions.get());
        assertEquals(1, forumProvider.enrichments.get());

        assertEquals(0, count("stats_event"));
        assertEquals(0, count("stats_link"));
        assertEquals(summariesBefore, count("share_summary_run"));
        try (Stream<Path> metadata = Files.list(TEST_DIR.resolve("cache").resolve("meta"))) {
            assertEquals(2, metadata.count(), "only the base preview and the enriched content entries, no styled title");
        }
    }

    @Test
    void readLinkContentTruncatesToMaxChars() throws Exception {
        forumProvider.longBody.set(true);

        JsonNode structured = rpc(1, "tools/call", Map.of("name", "read_link_content", "arguments", Map.of("url", TOPIC, "maxChars", 500)))
                .path("result").path("structuredContent");

        assertTrue(structured.path("truncated").asBoolean());
        String rawContent = structured.path("rawContent").asText();
        assertEquals(500, rawContent.codePointCount(0, rawContent.length()));
    }

    @Test
    void unsupportedAndFailingLinksReturnToolErrorsWithGuidance() throws Exception {
        JsonNode unsupported = rpc(1, "tools/call", Map.of("name", "read_link_content",
                "arguments", Map.of("url", "https://news.example.org/story/1"))).path("result");
        assertTrue(unsupported.path("isError").asBoolean());
        assertEquals("error", unsupported.path("structuredContent").path("status").asText());
        assertEquals("UNSUPPORTED_URL", unsupported.path("structuredContent").path("code").asText());
        assertTrue(unsupported.path("structuredContent").path("guidance").asText().contains("web scraper"));

        JsonNode invalid = rpc(2, "tools/call", Map.of("name", "read_link_content",
                "arguments", Map.of("url", "javascript:alert(1)"))).path("result");
        assertEquals("INVALID_URL", invalid.path("structuredContent").path("code").asText());

        forumProvider.fail.set(true);
        JsonNode failed = rpc(3, "tools/call", Map.of("name", "read_link_content", "arguments", Map.of("url", TOPIC)))
                .path("result");
        assertTrue(failed.path("isError").asBoolean());
        assertEquals("UPSTREAM_FETCH_FAILED", failed.path("structuredContent").path("code").asText());
        assertTrue(failed.path("structuredContent").path("guidance").asText().contains("Do not retry"));
        assertFalse(failed.toString().contains("10.0.0.7"), "upstream error details must not leak");
        assertFalse(failed.toString().contains("Exception"));
        assertEquals(0, count("stats_event"));
    }

    @Test
    void invalidToolCallsAreRejected() throws Exception {
        assertEquals(-32602, rpc(1, "tools/call", Map.of("name", "delete_everything", "arguments", Map.of()))
                .path("error").path("code").asInt());
        assertEquals(-32602, rpc(2, "tools/call", Map.of("name", "read_link_content", "arguments", List.of(TOPIC)))
                .path("error").path("code").asInt());

        List<Map<String, Object>> badArguments = List.of(
                Map.of(),
                Map.of("url", ""),
                Map.of("url", 42),
                Map.of("url", "https://forum.example.com/t/" + "1".repeat(2048)),
                Map.of("url", TOPIC, "maxChars", 499),
                Map.of("url", TOPIC, "maxChars", 12001),
                Map.of("url", TOPIC, "maxChars", 600.5),
                Map.of("url", TOPIC, "maxChars", "600"),
                Map.of("url", TOPIC, "style", "FUN")
        );
        int id = 3;
        for (Map<String, Object> arguments : badArguments) {
            JsonNode result = rpc(id++, "tools/call", Map.of("name", "read_link_content", "arguments", arguments)).path("result");
            assertTrue(result.path("isError").asBoolean(), arguments.toString());
            assertEquals("INVALID_ARGUMENT", result.path("structuredContent").path("code").asText(), arguments.toString());
        }
        assertEquals(0, forumProvider.resolutions.get());
    }

    @Test
    void endpointIsDisabledWithoutAToken() throws Exception {
        LinkPeekProperties properties = new LinkPeekProperties();
        properties.getMcp().setToken("  ");
        MockMvc disabled = MockMvcBuilders.standaloneSetup(new McpController(null, properties, objectMapper)).build();

        disabled.perform(post("/mcp").header(HttpHeaders.AUTHORIZATION, "Bearer  ")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rpcBody(1, "ping", Map.of())))
                .andExpect(status().isNotFound());
        disabled.perform(get("/mcp")).andExpect(status().isNotFound());
        disabled.perform(delete("/mcp")).andExpect(status().isNotFound());
    }

    private JsonNode rpc(int id, String method, Object params) throws Exception {
        String response = mockMvc.perform(post("/mcp")
                        .header(HttpHeaders.AUTHORIZATION, BEARER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                        .content(rpcBody(id, method, params)))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        JsonNode node = objectMapper.readTree(response);
        assertEquals(id, node.path("id").asInt());
        return node;
    }

    private String rpcBody(int id, String method, Object params) throws Exception {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("jsonrpc", "2.0");
        message.put("id", id);
        message.put("method", method);
        message.put("params", params);
        return objectMapper.writeValueAsString(message);
    }

    private long count(String table) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new java.util.ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    @TestConfiguration
    static class ForumProviderConfiguration {
        @Bean
        ForumProvider forumProvider() {
            return new ForumProvider();
        }
    }

    /** Like V2EX: the base preview carries the main post, enrichment adds the replies. */
    static final class ForumProvider implements PreviewProvider {
        private final AtomicInteger resolutions = new AtomicInteger();
        private final AtomicInteger enrichments = new AtomicInteger();
        private final AtomicBoolean fail = new AtomicBoolean();
        private final AtomicBoolean longBody = new AtomicBoolean();

        void reset() {
            resolutions.set(0);
            enrichments.set(0);
            fail.set(false);
            longBody.set(false);
        }

        @Override
        public String getId() {
            return "forum";
        }

        @Override
        public boolean supports(URI sourceUrl) {
            return "forum.example.com".equals(sourceUrl.getHost());
        }

        @Override
        public URI canonicalize(URI sourceUrl) {
            return URI.create("https://forum.example.com" + sourceUrl.getPath());
        }

        @Override
        public PreviewMetadata resolve(URI sourceUrl) {
            resolutions.incrementAndGet();
            if (fail.get()) {
                throw new UpstreamFetchException("Proxy 10.0.0.7:7890 refused the connection");
            }
            String body = longBody.get() ? "长".repeat(3000) : "主楼";
            return new PreviewMetadata(
                    sourceUrl.toString(),
                    canonicalize(sourceUrl).toString(),
                    getId(),
                    "Forum topic 42",
                    "Topic description",
                    "Example Forum",
                    "generated://forum/title-card",
                    1200,
                    630,
                    ContentType.ARTICLE,
                    "原标题\nForum topic 42\n\n正文\n" + body
            );
        }

        @Override
        public PreviewMetadata enrichForAiTitle(PreviewMetadata metadata, URI sourceUrl) {
            enrichments.incrementAndGet();
            return new PreviewMetadata(
                    metadata.sourceUrl(),
                    metadata.canonicalUrl(),
                    metadata.providerId(),
                    metadata.title(),
                    metadata.description(),
                    metadata.siteName(),
                    metadata.thumbnailUrl(),
                    metadata.imageWidth(),
                    metadata.imageHeight(),
                    metadata.contentType(),
                    metadata.rawContent() + "\n\n回帖\n1. 第一条回复"
            );
        }
    }
}
