package io.github.shigella520.linkpeek.server.config;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.sqlite.SQLiteDataSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StatisticsConfigurationTest {
    @Test
    void schemaInitializerAddsMissingAiStatsColumnsIdempotently() throws IOException {
        Path tempDir = Files.createTempDirectory("linkpeek-schema-test");
        try {
            SQLiteDataSource dataSource = new SQLiteDataSource();
            dataSource.setUrl("jdbc:sqlite:" + tempDir.resolve("stats.db"));
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            jdbcTemplate.execute("""
                    CREATE TABLE stats_event (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        occurred_at INTEGER NOT NULL,
                        event_type TEXT NOT NULL,
                        preview_key TEXT,
                        provider_id TEXT,
                        http_status INTEGER NOT NULL,
                        cache_hit INTEGER NOT NULL,
                        duration_ms INTEGER NOT NULL,
                        client_type TEXT NOT NULL,
                        error_code TEXT
                    )
                    """);

            initializeSchema(dataSource);
            initializeSchema(dataSource);

            assertTrue(hasColumn(jdbcTemplate, "stats_event", "ai_requested"));
            assertTrue(hasColumn(jdbcTemplate, "stats_event", "ai_succeeded"));
            assertTrue(hasColumn(jdbcTemplate, "stats_event", "source_url"));
            assertTrue(hasColumn(jdbcTemplate, "stats_event", "requested_style"));
            assertTrue(hasColumn(jdbcTemplate, "stats_event", "actual_style"));
            assertTrue(hasColumn(jdbcTemplate, "stats_event", "ai_provider_names"));
            assertTrue(hasColumn(jdbcTemplate, "stats_event", "ai_duration_ms"));
            assertTrue(hasColumn(jdbcTemplate, "stats_event", "crawl_duration_ms"));
            assertTrue(hasColumn(jdbcTemplate, "ai_provider", "request_timeout_seconds"));
            assertTrue(hasColumn(jdbcTemplate, "share_summary_task", "min_links"));
            jdbcTemplate.update("""
                    INSERT INTO stats_event (
                        occurred_at,
                        event_type,
                        http_status,
                        cache_hit,
                        duration_ms,
                        client_type
                    )
                    VALUES (?, ?, ?, ?, ?, ?)
                    """, 1L, "PREVIEW_CREATED", 200, 0, 10L, "CRAWLER");
            assertEquals(
                    1,
                    jdbcTemplate.queryForObject(
                            "SELECT COUNT(*) FROM stats_event WHERE ai_requested = 0 AND ai_succeeded = 0",
                            Integer.class
                    )
            );
            assertEquals(
                    1,
                    jdbcTemplate.queryForObject(
                            "SELECT COUNT(*) FROM stats_event WHERE ai_duration_ms = 0 AND crawl_duration_ms = 0",
                            Integer.class
                    )
            );
            jdbcTemplate.update("""
                    INSERT INTO ai_provider (
                        name,
                        enabled,
                        sort_order,
                        base_url,
                        api_kind,
                        model,
                        api_key,
                        updated_at
                    )
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """, "OpenAI", 1, 10, "https://api.openai.com/v1", "RESPONSES", "gpt-test", "sk-test", 1L);
            assertEquals(
                    1,
                    jdbcTemplate.queryForObject(
                            "SELECT COUNT(*) FROM ai_provider WHERE request_timeout_seconds = 45",
                            Integer.class
                    )
            );
            jdbcTemplate.update("""
                    INSERT INTO provider_config (
                        provider_id,
                        config_key,
                        config_value,
                        updated_at
                    )
                    VALUES (?, ?, ?, ?)
                    """, "ai_provider", "auto_downgrade_timeout_threshold", "2", 1L);

            initializeSchema(dataSource);
            initializeSchema(dataSource);

            assertEquals(
                    0,
                    jdbcTemplate.queryForObject(
                            """
                                    SELECT COUNT(*)
                                    FROM provider_config
                                    WHERE provider_id = 'ai_provider'
                                      AND config_key = 'auto_downgrade_timeout_threshold'
                                    """,
                            Integer.class
                    )
            );
        } finally {
            Files.walk(tempDir)
                    .sorted(Comparator.reverseOrder())
                    .forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (IOException exception) {
                            throw new IllegalStateException(exception);
                        }
                    });
        }
    }

    @Test
    void schemaInitializerDropsOldShareSummaryDataWhenRemovingDayOfMonth() throws IOException {
        Path tempDir = Files.createTempDirectory("linkpeek-share-summary-schema-test");
        try {
            SQLiteDataSource dataSource = new SQLiteDataSource();
            dataSource.setUrl("jdbc:sqlite:" + tempDir.resolve("stats.db"));
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            jdbcTemplate.execute("""
                    CREATE TABLE share_summary_task (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        name TEXT NOT NULL,
                        enabled INTEGER NOT NULL,
                        period_type TEXT NOT NULL,
                        run_time TEXT NOT NULL,
                        day_of_week INTEGER,
                        day_of_month INTEGER,
                        prompt TEXT NOT NULL,
                        max_links INTEGER NOT NULL,
                        created_at INTEGER NOT NULL,
                        updated_at INTEGER NOT NULL
                    )
                    """);
            jdbcTemplate.execute("""
                    CREATE TABLE share_summary_run (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        task_id INTEGER NOT NULL,
                        task_name TEXT NOT NULL,
                        trigger_type TEXT NOT NULL,
                        period_type TEXT NOT NULL,
                        window_start INTEGER NOT NULL,
                        window_end INTEGER NOT NULL,
                        status TEXT NOT NULL,
                        prompt_snapshot TEXT NOT NULL,
                        started_at INTEGER NOT NULL
                    )
                    """);
            jdbcTemplate.execute("""
                    CREATE TABLE share_summary_image (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        run_id INTEGER NOT NULL,
                        status TEXT NOT NULL
                    )
                    """);
            jdbcTemplate.update("""
                    INSERT INTO share_summary_task (
                        name,
                        enabled,
                        period_type,
                        run_time,
                        day_of_month,
                        prompt,
                        max_links,
                        created_at,
                        updated_at
                    )
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, "旧月报", 1, "MONTHLY", "09:00", 15, "总结", 100, 1L, 1L);

            initializeSchema(dataSource);
            initializeSchema(dataSource);

            org.junit.jupiter.api.Assertions.assertFalse(hasColumn(jdbcTemplate, "share_summary_task", "day_of_month"));
            assertTrue(hasColumn(jdbcTemplate, "share_summary_task", "deleted"));
            assertTrue(hasColumn(jdbcTemplate, "share_summary_task", "min_links"));
            assertTrue(hasColumn(jdbcTemplate, "share_summary_task", "period_selection_mode"));
            assertTrue(hasColumn(jdbcTemplate, "share_summary_run", "link_count"));
            assertTrue(hasColumn(jdbcTemplate, "share_summary_run", "page_status"));
            org.junit.jupiter.api.Assertions.assertFalse(tableExists(jdbcTemplate, "share_summary_image"));
            assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM share_summary_task", Integer.class));
            assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM share_summary_run", Integer.class));
        } finally {
            Files.walk(tempDir)
                    .sorted(Comparator.reverseOrder())
                    .forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (IOException exception) {
                            throw new IllegalStateException(exception);
                        }
                    });
        }
    }

    @Test
    void schemaInitializerMovesLegacyShareSummaryPublishingToParrotBoxIdempotently() throws IOException {
        Path tempDir = Files.createTempDirectory("linkpeek-parrotbox-migration-test");
        try {
            SQLiteDataSource dataSource = new SQLiteDataSource();
            dataSource.setUrl("jdbc:sqlite:" + tempDir.resolve("stats.db"));
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            new ResourceDatabasePopulator(new ClassPathResource("db/stats-schema-before-parrotbox.sql")).execute(dataSource);
            jdbcTemplate.execute("ALTER TABLE share_summary_run ADD COLUMN ai_input_tokens INTEGER");
            jdbcTemplate.execute("ALTER TABLE share_summary_run ADD COLUMN ai_output_tokens INTEGER");
            jdbcTemplate.update("""
                    INSERT INTO share_summary_task (id, name, enabled, period_type, run_time, prompt, max_links, created_at, updated_at)
                    VALUES (1, '周报', 1, 'WEEKLY', '09:00', '总结', 100, 1, 1)
                    """);
            // 1: original whose regenerated version 2 was published; 3: its later failed version.
            insertLegacyRun(jdbcTemplate, 1, "SCHEDULED", "SUCCESS", "旧版报告", 100L);
            insertLegacyRun(jdbcTemplate, 2, "RETRY", "SUCCESS", "重新生成后发布的报告", 200L);
            insertLegacyRun(jdbcTemplate, 3, "RETRY", "FAILED", null, null);
            // 4: never regenerated; 5: regenerated, but its version 6 never published.
            insertLegacyRun(jdbcTemplate, 4, "MANUAL", "SUCCESS", "独立报告", 300L);
            insertLegacyRun(jdbcTemplate, 5, "SCHEDULED", "SUCCESS", "原报告", 400L);
            insertLegacyRun(jdbcTemplate, 6, "RETRY", "SUCCESS", "未发布的新版本", 500L);
            jdbcTemplate.update("INSERT INTO share_summary_publication (root_run_id, published_run_id, share_url) VALUES (1, 2, 'https://old.example/share-summary/reports/a')");
            jdbcTemplate.update("INSERT INTO share_summary_publication (root_run_id, published_run_id, share_url) VALUES (5, 5, NULL)");
            insertRevision(jdbcTemplate, 2, 1, "SUCCESS", "k1");
            insertRevision(jdbcTemplate, 3, 1, "FAILED", "k2");
            insertRevision(jdbcTemplate, 6, 5, "PARTIAL_FAILED", "k3");
            jdbcTemplate.update("INSERT INTO share_summary_regeneration_request (root_run_id, request_key, run_id) VALUES (1, 'k1', 2)");
            jdbcTemplate.update("""
                    INSERT INTO share_summary_image (run_id, attempt_no, status, provider_type, model, image_size, output_format,
                        prompt_snapshot, public_token, og_title, og_description, created_at)
                    VALUES (1, 1, 'SUCCESS', 'OPENAI_COMPATIBLE', 'image-model', 'auto', 'png', 'prompt', 'token-a', 'title', 'description', 1)
                    """);
            jdbcTemplate.update("""
                    INSERT INTO share_summary_audio (run_id, attempt_no, status, provider_type, voice, speed, pitch, style, output_format,
                        text_snapshot, created_at)
                    VALUES (2, 1, 'SUCCESS', 'OPENAI_COMPATIBLE', 'voice', 1.2, 0, 'newscast', 'mp3', 'text', 1)
                    """);
            jdbcTemplate.update("INSERT INTO share_summary_audio_token (audio_id, public_token) VALUES (1, 'a_token')");
            jdbcTemplate.update("INSERT INTO share_summary_image_config (id, enabled, api_key) VALUES (1, 1, 'sk-old-image')");
            jdbcTemplate.update("INSERT INTO share_summary_audio_config (id, enabled, api_key) VALUES (1, 1, 'sk-old-audio')");
            insertNotificationTask(jdbcTemplate, 1, "SHARE_SUMMARY_IMAGE_SUCCESS",
                    "{{run.taskName}}：{{ image.ogShareUrl }} {{image.ogPageUrl}} {{image.ogTitle}} 封面 {{image.ogImageUrl}} 模型 {{image.model}}");
            insertNotificationTask(jdbcTemplate, 2, "SHARE_SUMMARY_IMAGE_FAILED",
                    "#{{image.runId}} {{image.status}} {{image.errorMessage}} {{error.type}}");
            insertNotificationTask(jdbcTemplate, 3, "SHARE_SUMMARY_AUDIO_FAILED",
                    "{{audio.audioUrl}} {{audio.status}} {{audio.errorMessage}} {{audio.voice}}");
            insertNotificationTask(jdbcTemplate, 4, "AI_PROVIDER_REQUEST_FAILED", "{{provider.name}} {{image.ogTitle}}");
            jdbcTemplate.update("""
                    INSERT INTO notification_delivery (event_type, event_key, notification_task_id, notification_task_name, channel_id,
                        channel_name, status, request_url, created_at)
                    VALUES ('SHARE_SUMMARY_IMAGE_SUCCESS', 'SHARE_SUMMARY_IMAGE_SUCCESS:1', 1, 'task', 1, 'channel', 'SUCCESS', 'https://hook.example', 1)
                    """);

            initializeSchema(dataSource);
            assertMigratedShareSummaryPublishing(jdbcTemplate);
            initializeSchema(dataSource);
            initializeSchema(dataSource);
            assertMigratedShareSummaryPublishing(jdbcTemplate);
        } finally {
            Files.walk(tempDir)
                    .sorted(Comparator.reverseOrder())
                    .forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (IOException exception) {
                            throw new IllegalStateException(exception);
                        }
                    });
        }
    }

    private void assertMigratedShareSummaryPublishing(JdbcTemplate jdbcTemplate) {
        for (String table : List.of("share_summary_image", "share_summary_image_config", "share_summary_audio",
                "share_summary_audio_config", "share_summary_publication", "share_summary_revision",
                "share_summary_regeneration_request", "share_summary_audio_token")) {
            org.junit.jupiter.api.Assertions.assertFalse(tableExists(jdbcTemplate, table), table);
        }
        assertEquals(List.of(1L, 4L, 5L), jdbcTemplate.queryForList("SELECT id FROM share_summary_run ORDER BY id", Long.class));
        // The original keeps its identity and shows the text that was published for it.
        Map<String, Object> regenerated = jdbcTemplate.queryForMap("SELECT * FROM share_summary_run WHERE id = 1");
        assertEquals("重新生成后发布的报告", regenerated.get("report"));
        assertEquals("SCHEDULED", regenerated.get("trigger_type"));
        assertEquals(200, ((Number) regenerated.get("ai_input_tokens")).intValue());
        assertEquals("原报告", jdbcTemplate.queryForObject("SELECT report FROM share_summary_run WHERE id = 5", String.class));
        assertEquals("独立报告", jdbcTemplate.queryForObject("SELECT report FROM share_summary_run WHERE id = 4", String.class));
        for (String column : List.of("parrotbox_page_id", "parrotbox_page_url", "page_status", "cover_status", "cover_url",
                "narration_status", "narration_url", "publish_error", "publish_requested_at", "publish_settled_at",
                "regeneration_status", "regeneration_error", "regeneration_request_key")) {
            assertTrue(hasColumn(jdbcTemplate, "share_summary_run", column), column);
        }
        assertEquals(3, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM share_summary_run WHERE page_status = 'NOT_PUBLISHED'", Integer.class));

        Map<Long, Map<String, Object>> tasks = new java.util.HashMap<>();
        jdbcTemplate.queryForList("SELECT id, event_type, template_json FROM notification_task")
                .forEach(row -> tasks.put(((Number) row.get("id")).longValue(), row));
        assertEquals("SHARE_SUMMARY_PAGE_READY", tasks.get(1L).get("event_type"));
        assertEquals("{{run.taskName}}：{{page.url}} {{page.url}} {{page.title}} 封面 {{page.coverUrl}} 模型 {{image.model}}",
                tasks.get(1L).get("template_json"));
        assertEquals("SHARE_SUMMARY_PAGE_FAILED", tasks.get(2L).get("event_type"));
        assertEquals("#{{run.id}} {{page.coverStatus}} {{error.message}} {{error.type}}", tasks.get(2L).get("template_json"));
        assertEquals("SHARE_SUMMARY_PAGE_FAILED", tasks.get(3L).get("event_type"));
        assertEquals("{{page.narrationUrl}} {{page.narrationStatus}} {{error.message}} {{audio.voice}}", tasks.get(3L).get("template_json"));
        assertEquals("AI_PROVIDER_REQUEST_FAILED", tasks.get(4L).get("event_type"));
        assertEquals("{{provider.name}} {{image.ogTitle}}", tasks.get(4L).get("template_json"));
        // Fully mapped templates are valid for the new events; unmapped placeholders are left for the admin to fix.
        io.github.shigella520.linkpeek.server.admin.service.NotificationTemplateService templates =
                new io.github.shigella520.linkpeek.server.admin.service.NotificationTemplateService(new com.fasterxml.jackson.databind.ObjectMapper());
        assertTrue(templates.validate("SHARE_SUMMARY_PAGE_FAILED", (String) tasks.get(2L).get("template_json")).valid());
        assertEquals(List.of("image.model"),
                templates.validate("SHARE_SUMMARY_PAGE_READY", (String) tasks.get(1L).get("template_json")).invalidPlaceholders());
        assertEquals("SHARE_SUMMARY_IMAGE_SUCCESS", jdbcTemplate.queryForObject("SELECT event_type FROM notification_delivery", String.class));
    }

    private void insertLegacyRun(JdbcTemplate jdbcTemplate, long id, String triggerType, String status, String report, Long inputTokens) {
        jdbcTemplate.update("""
                INSERT INTO share_summary_run (id, task_id, task_name, trigger_type, period_type, window_start, window_end, status,
                    link_count, unique_link_count, input_link_count, prompt_snapshot, ai_provider_names, ai_duration_ms,
                    ai_input_tokens, report, started_at, finished_at)
                VALUES (?, 1, '周报', ?, 'WEEKLY', 1000, 2000, ?, 3, 2, 2, '总结', 'local', 10, ?, ?, ?, ?)
                """, id, triggerType, status, inputTokens, report, id * 10, id * 10 + 5);
    }

    private void insertRevision(JdbcTemplate jdbcTemplate, long runId, long rootRunId, String status, String key) {
        jdbcTemplate.update("""
                INSERT INTO share_summary_revision (run_id, root_run_id, status, request_key, input_snapshot, image_config_snapshot,
                    audio_config_snapshot, title, description, created_at, updated_at, deadline)
                VALUES (?, ?, ?, ?, '{}', '{}', '{}', 'title', 'description', 1, 1, 1)
                """, runId, rootRunId, status, key);
    }

    private void insertNotificationTask(JdbcTemplate jdbcTemplate, long id, String eventType, String template) {
        jdbcTemplate.update("""
                INSERT INTO notification_task (id, name, enabled, event_type, filters_json, template_json, created_at, updated_at)
                VALUES (?, ?, 1, ?, '{"shareSummaryTaskIds":[],"periodTypes":[],"triggerTypes":[]}', ?, 1, 1)
                """, id, "task-" + id, eventType, template);
    }

    private boolean tableExists(JdbcTemplate jdbcTemplate, String tableName) {
        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = ?", Integer.class, tableName);
        return count != null && count > 0;
    }

    private void initializeSchema(SQLiteDataSource dataSource) {
        new StatisticsConfiguration.StatisticsSchemaInitializer(
                dataSource,
                new ResourceDatabasePopulator(new ClassPathResource("db/stats-schema.sql"))
        );
    }

    private boolean hasColumn(JdbcTemplate jdbcTemplate, String tableName, String columnName) {
        return jdbcTemplate.queryForList("PRAGMA table_info(" + tableName + ")")
                .stream()
                .map(row -> String.valueOf(row.get("name")).toLowerCase(Locale.ROOT))
                .anyMatch(columnName::equals);
    }
}
