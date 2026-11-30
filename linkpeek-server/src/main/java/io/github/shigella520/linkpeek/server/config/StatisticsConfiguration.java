package io.github.shigella520.linkpeek.server.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Configuration
public class StatisticsConfiguration {
    @Bean
    public DataSource dataSource(LinkPeekProperties properties) throws IOException {
        Path dbPath = properties.getStatsDbPath().toAbsolutePath().normalize();
        Path parent = dbPath.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        SQLiteConfig config = new SQLiteConfig();
        config.setJournalMode(SQLiteConfig.JournalMode.WAL);
        config.setSynchronous(SQLiteConfig.SynchronousMode.NORMAL);
        config.setBusyTimeout(5_000);
        config.enforceForeignKeys(false);

        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + dbPath);
        return dataSource;
    }

    @Bean
    public DataSourceTransactionManager transactionManager(DataSource dataSource) {
        return new DataSourceTransactionManager(dataSource);
    }

    @Bean
    public ResourceDatabasePopulator statisticsSchemaPopulator() {
        return new ResourceDatabasePopulator(new ClassPathResource("db/stats-schema.sql"));
    }

    @Bean
    public StatisticsSchemaInitializer statisticsSchemaInitializer(
            DataSource dataSource,
            ResourceDatabasePopulator statisticsSchemaPopulator
    ) {
        return new StatisticsSchemaInitializer(dataSource, statisticsSchemaPopulator);
    }

    @Bean
    public Clock clock() {
        return Clock.systemDefaultZone();
    }

    public static final class StatisticsSchemaInitializer {
        static final List<String> LEGACY_SHARE_SUMMARY_PUBLISHING_TABLES = List.of(
                "share_summary_image",
                "share_summary_image_config",
                "share_summary_audio",
                "share_summary_audio_config",
                "share_summary_publication",
                "share_summary_revision",
                "share_summary_regeneration_request",
                "share_summary_audio_token"
        );
        /** Old image/audio event placeholders with a direct share page equivalent. */
        static final Map<String, String> LEGACY_SHARE_SUMMARY_PLACEHOLDERS = legacyShareSummaryPlaceholders();

        private static Map<String, String> legacyShareSummaryPlaceholders() {
            Map<String, String> placeholders = new LinkedHashMap<>();
            placeholders.put("image.ogShareUrl", "page.url");
            placeholders.put("image.ogPageUrl", "page.url");
            placeholders.put("image.ogTitle", "page.title");
            placeholders.put("image.ogImageUrl", "page.coverUrl");
            placeholders.put("image.imageUrl", "page.coverUrl");
            placeholders.put("image.status", "page.coverStatus");
            placeholders.put("image.errorMessage", "error.message");
            placeholders.put("image.runId", "run.id");
            placeholders.put("audio.audioUrl", "page.narrationUrl");
            placeholders.put("audio.status", "page.narrationStatus");
            placeholders.put("audio.errorMessage", "error.message");
            placeholders.put("audio.runId", "run.id");
            return java.util.Collections.unmodifiableMap(placeholders);
        }

        public StatisticsSchemaInitializer(
                DataSource dataSource,
                ResourceDatabasePopulator statisticsSchemaPopulator
        ) {
            rebuildShareSummaryTablesWithoutDayOfMonth(new JdbcTemplate(dataSource));
            statisticsSchemaPopulator.execute(dataSource);
            applyIdempotentMigrations(dataSource);
        }

        private void applyIdempotentMigrations(DataSource dataSource) {
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            ensureColumn(jdbcTemplate, "stats_event", "ai_requested", "INTEGER NOT NULL DEFAULT 0");
            ensureColumn(jdbcTemplate, "stats_event", "ai_succeeded", "INTEGER NOT NULL DEFAULT 0");
            ensureColumn(jdbcTemplate, "stats_event", "source_url", "TEXT");
            ensureColumn(jdbcTemplate, "stats_event", "requested_style", "TEXT");
            ensureColumn(jdbcTemplate, "stats_event", "actual_style", "TEXT");
            ensureColumn(jdbcTemplate, "stats_event", "ai_provider_names", "TEXT");
            ensureColumn(jdbcTemplate, "stats_event", "ai_duration_ms", "INTEGER NOT NULL DEFAULT 0");
            ensureColumn(jdbcTemplate, "stats_event", "crawl_duration_ms", "INTEGER NOT NULL DEFAULT 0");
            // Token counts are nullable: older events and gateways that do not report usage stay unknown.
            ensureColumn(jdbcTemplate, "stats_event", "ai_input_tokens", "INTEGER");
            ensureColumn(jdbcTemplate, "stats_event", "ai_output_tokens", "INTEGER");
            ensureColumn(jdbcTemplate, "ai_provider", "request_timeout_seconds", "INTEGER NOT NULL DEFAULT 45");
            deleteLegacyAiProviderTimeoutDowngradeConfig(jdbcTemplate);
            rebuildShareSummaryTablesWithoutDayOfMonth(jdbcTemplate);
            ensureColumn(jdbcTemplate, "share_summary_task", "deleted", "INTEGER NOT NULL DEFAULT 0");
            ensureColumn(jdbcTemplate, "share_summary_task", "deleted_at", "INTEGER");
            ensureColumn(jdbcTemplate, "share_summary_task", "min_links", "INTEGER NOT NULL DEFAULT 1");
            ensureColumn(jdbcTemplate, "share_summary_task", "period_selection_mode", "TEXT NOT NULL DEFAULT 'CURRENT'");
            ensureColumn(jdbcTemplate, "share_summary_run", "ai_input_tokens", "INTEGER");
            ensureColumn(jdbcTemplate, "share_summary_run", "ai_output_tokens", "INTEGER");
            ensureShareSummaryPageColumns(jdbcTemplate);
            dropLegacyShareSummaryPublishing(jdbcTemplate);
            ensureNotificationTables(jdbcTemplate);
            migrateShareSummaryNotificationTasks(jdbcTemplate);
        }

        private void ensureShareSummaryPageColumns(JdbcTemplate jdbcTemplate) {
            ensureColumn(jdbcTemplate, "share_summary_run", "parrotbox_page_id", "TEXT");
            ensureColumn(jdbcTemplate, "share_summary_run", "parrotbox_page_url", "TEXT");
            ensureColumn(jdbcTemplate, "share_summary_run", "page_status", "TEXT NOT NULL DEFAULT 'NOT_PUBLISHED'");
            ensureColumn(jdbcTemplate, "share_summary_run", "cover_status", "TEXT");
            ensureColumn(jdbcTemplate, "share_summary_run", "cover_url", "TEXT");
            ensureColumn(jdbcTemplate, "share_summary_run", "narration_status", "TEXT");
            ensureColumn(jdbcTemplate, "share_summary_run", "narration_url", "TEXT");
            ensureColumn(jdbcTemplate, "share_summary_run", "publish_error", "TEXT");
            ensureColumn(jdbcTemplate, "share_summary_run", "publish_requested_at", "INTEGER");
            ensureColumn(jdbcTemplate, "share_summary_run", "publish_settled_at", "INTEGER");
            ensureColumn(jdbcTemplate, "share_summary_run", "regeneration_status", "TEXT");
            ensureColumn(jdbcTemplate, "share_summary_run", "regeneration_error", "TEXT");
            ensureColumn(jdbcTemplate, "share_summary_run", "regeneration_request_key", "TEXT");
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_share_summary_run_page_status ON share_summary_run (page_status)");
        }

        /**
         * Share images, audio, public report pages and the version store moved to ParrotBox; their
         * history is abandoned. Each "整体重新生成" version was an extra share_summary_run row linked
         * through share_summary_revision; the admin showed the published version's text under the
         * original run. That text is copied into the original run before the version rows are deleted,
         * so each report appears once with the text it last showed. Every step is safe to repeat.
         */
        private void dropLegacyShareSummaryPublishing(JdbcTemplate jdbcTemplate) {
            if (tableExists(jdbcTemplate, "share_summary_revision")) {
                if (tableExists(jdbcTemplate, "share_summary_publication")) {
                    jdbcTemplate.update("""
                            UPDATE share_summary_run
                            SET (status, link_count, unique_link_count, input_link_count, prompt_snapshot,
                                 ai_provider_names, ai_duration_ms, ai_input_tokens, ai_output_tokens,
                                 report, error_message, finished_at) = (
                                SELECT v.status, v.link_count, v.unique_link_count, v.input_link_count, v.prompt_snapshot,
                                       v.ai_provider_names, v.ai_duration_ms, v.ai_input_tokens, v.ai_output_tokens,
                                       v.report, v.error_message, v.finished_at
                                FROM share_summary_publication p
                                JOIN share_summary_run v ON v.id = p.published_run_id
                                WHERE p.root_run_id = share_summary_run.id
                            )
                            WHERE id IN (
                                SELECT p.root_run_id
                                FROM share_summary_publication p
                                JOIN share_summary_run v ON v.id = p.published_run_id
                                WHERE p.published_run_id != p.root_run_id
                                  AND v.status = 'SUCCESS'
                            )
                            """);
                }
                jdbcTemplate.update("""
                        DELETE FROM share_summary_run
                        WHERE id IN (SELECT run_id FROM share_summary_revision WHERE run_id != root_run_id)
                        """);
            }
            for (String table : LEGACY_SHARE_SUMMARY_PUBLISHING_TABLES) {
                jdbcTemplate.execute("DROP TABLE IF EXISTS " + table);
            }
        }

        /**
         * The three image/audio share summary events were replaced by the share page events. Tasks
         * keep their channels and filters; template placeholders with a clear new equivalent are
         * rewritten, others are left as they are (the task then fails template validation until edited).
         */
        private void migrateShareSummaryNotificationTasks(JdbcTemplate jdbcTemplate) {
            List<Map<String, Object>> tasks = jdbcTemplate.queryForList("""
                    SELECT id, event_type, template_json
                    FROM notification_task
                    WHERE event_type IN ('SHARE_SUMMARY_IMAGE_SUCCESS', 'SHARE_SUMMARY_IMAGE_FAILED', 'SHARE_SUMMARY_AUDIO_FAILED')
                    """);
            for (Map<String, Object> task : tasks) {
                String eventType = String.valueOf(task.get("event_type"));
                String newEventType = "SHARE_SUMMARY_IMAGE_SUCCESS".equals(eventType)
                        ? "SHARE_SUMMARY_PAGE_READY"
                        : "SHARE_SUMMARY_PAGE_FAILED";
                Object template = task.get("template_json");
                jdbcTemplate.update(
                        "UPDATE notification_task SET event_type = ?, template_json = ? WHERE id = ?",
                        newEventType,
                        template == null ? null : rewriteLegacyShareSummaryPlaceholders(template.toString()),
                        task.get("id")
                );
            }
        }

        static String rewriteLegacyShareSummaryPlaceholders(String template) {
            String rewritten = template;
            for (Map.Entry<String, String> entry : LEGACY_SHARE_SUMMARY_PLACEHOLDERS.entrySet()) {
                rewritten = Pattern.compile("\\{\\{\\s*" + Pattern.quote(entry.getKey()) + "\\s*}}")
                        .matcher(rewritten)
                        .replaceAll(Matcher.quoteReplacement("{{" + entry.getValue() + "}}"));
            }
            return rewritten;
        }

        private void ensureNotificationTables(JdbcTemplate jdbcTemplate) {
            ensureTable(jdbcTemplate, "notification_channel", """
                    CREATE TABLE IF NOT EXISTS notification_channel (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        name TEXT NOT NULL,
                        enabled INTEGER NOT NULL,
                        type TEXT NOT NULL,
                        url TEXT NOT NULL,
                        method TEXT NOT NULL,
                        headers_json TEXT,
                        body_template TEXT NOT NULL DEFAULT '{{message.bodyJson}}',
                        secret TEXT,
                        timeout_seconds INTEGER NOT NULL,
                        created_at INTEGER NOT NULL,
                        updated_at INTEGER NOT NULL
                    )
                    """);
            ensureColumn(jdbcTemplate, "notification_channel", "body_template", "TEXT NOT NULL DEFAULT '{{message.bodyJson}}'");
            ensureTable(jdbcTemplate, "notification_task", """
                    CREATE TABLE IF NOT EXISTS notification_task (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        name TEXT NOT NULL,
                        enabled INTEGER NOT NULL,
                        event_type TEXT NOT NULL,
                        filters_json TEXT,
                        template_json TEXT NOT NULL,
                        created_at INTEGER NOT NULL,
                        updated_at INTEGER NOT NULL
                    )
                    """);
            ensureTable(jdbcTemplate, "notification_task_channel", """
                    CREATE TABLE IF NOT EXISTS notification_task_channel (
                        task_id INTEGER NOT NULL,
                        channel_id INTEGER NOT NULL,
                        PRIMARY KEY (task_id, channel_id)
                    )
                    """);
            ensureTable(jdbcTemplate, "notification_delivery", """
                    CREATE TABLE IF NOT EXISTS notification_delivery (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        event_type TEXT NOT NULL,
                        event_key TEXT NOT NULL,
                        notification_task_id INTEGER NOT NULL,
                        notification_task_name TEXT NOT NULL,
                        channel_id INTEGER NOT NULL,
                        channel_name TEXT NOT NULL,
                        status TEXT NOT NULL,
                        attempt_count INTEGER NOT NULL DEFAULT 0,
                        request_url TEXT NOT NULL,
                        request_body TEXT,
                        request_body_snapshot TEXT,
                        response_status INTEGER,
                        response_body_snapshot TEXT,
                        error_message TEXT,
                        duration_ms INTEGER NOT NULL DEFAULT 0,
                        created_at INTEGER NOT NULL,
                        finished_at INTEGER
                    )
                    """);
            ensureColumn(jdbcTemplate, "notification_delivery", "request_body", "TEXT");
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_notification_channel_enabled ON notification_channel (enabled, type)");
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_notification_task_event_enabled ON notification_task (event_type, enabled)");
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_notification_delivery_event_key ON notification_delivery (event_key)");
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_notification_delivery_status_created ON notification_delivery (status, created_at)");
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_notification_delivery_task_created ON notification_delivery (notification_task_id, created_at)");
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_notification_delivery_channel_created ON notification_delivery (channel_id, created_at)");
        }

        private void ensureTable(JdbcTemplate jdbcTemplate, String tableName, String createSql) {
            if (!tableExists(jdbcTemplate, tableName)) {
                jdbcTemplate.execute(createSql);
            }
        }

        private void deleteLegacyAiProviderTimeoutDowngradeConfig(JdbcTemplate jdbcTemplate) {
            jdbcTemplate.update("""
                    DELETE FROM provider_config
                    WHERE provider_id = 'ai_provider'
                      AND config_key = 'auto_downgrade_timeout_threshold'
                    """);
        }

        private void rebuildShareSummaryTablesWithoutDayOfMonth(JdbcTemplate jdbcTemplate) {
            if (!tableExists(jdbcTemplate, "share_summary_task")
                    || !columnExists(jdbcTemplate, "share_summary_task", "day_of_month")) {
                return;
            }
            jdbcTemplate.execute("DROP TABLE IF EXISTS share_summary_run");
            jdbcTemplate.execute("DROP TABLE IF EXISTS share_summary_task");
            jdbcTemplate.execute("""
                    CREATE TABLE share_summary_task (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        name TEXT NOT NULL,
                        enabled INTEGER NOT NULL,
                        period_type TEXT NOT NULL,
                        period_selection_mode TEXT NOT NULL DEFAULT 'CURRENT',
                        run_time TEXT NOT NULL,
                        day_of_week INTEGER,
                        prompt TEXT NOT NULL,
                        max_links INTEGER NOT NULL,
                        min_links INTEGER NOT NULL DEFAULT 1,
                        deleted INTEGER NOT NULL DEFAULT 0,
                        deleted_at INTEGER,
                        created_at INTEGER NOT NULL,
                        updated_at INTEGER NOT NULL
                    )
                    """);
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_share_summary_task_enabled ON share_summary_task (enabled, deleted, period_type)");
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
                        link_count INTEGER NOT NULL DEFAULT 0,
                        unique_link_count INTEGER NOT NULL DEFAULT 0,
                        input_link_count INTEGER NOT NULL DEFAULT 0,
                        prompt_snapshot TEXT NOT NULL,
                        ai_provider_names TEXT,
                        ai_duration_ms INTEGER NOT NULL DEFAULT 0,
                        report TEXT,
                        error_message TEXT,
                        started_at INTEGER NOT NULL,
                        finished_at INTEGER
                    )
                    """);
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_share_summary_run_task_window ON share_summary_run (task_id, window_start, window_end)");
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_share_summary_run_started_at ON share_summary_run (started_at)");
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_share_summary_run_status ON share_summary_run (status)");
        }

        private void ensureColumn(
                JdbcTemplate jdbcTemplate,
                String tableName,
                String columnName,
                String columnDefinition
        ) {
            if (!columnExists(jdbcTemplate, tableName, columnName)) {
                jdbcTemplate.execute("ALTER TABLE " + tableName + " ADD COLUMN " + columnName + " " + columnDefinition);
            }
        }

        private boolean tableExists(JdbcTemplate jdbcTemplate, String tableName) {
            Integer count = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = ?",
                    Integer.class,
                    tableName
            );
            return count != null && count > 0;
        }

        private boolean columnExists(JdbcTemplate jdbcTemplate, String tableName, String columnName) {
            return jdbcTemplate.queryForList("PRAGMA table_info(" + tableName + ")")
                    .stream()
                    .map(row -> String.valueOf(row.get("name")).toLowerCase(Locale.ROOT))
                    .anyMatch(columnName::equals);
        }
    }
}
