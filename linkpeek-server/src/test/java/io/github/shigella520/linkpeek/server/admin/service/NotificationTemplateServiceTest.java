package io.github.shigella520.linkpeek.server.admin.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.shigella520.linkpeek.server.admin.model.NotificationEventType;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

class NotificationTemplateServiceTest {
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final NotificationTemplateService service = new NotificationTemplateService(objectMapper);

    @Test
    void rendersStringAndNumericPlaceholdersToValidJson() throws Exception {
        String rendered = service.render(
                NotificationEventType.SHARE_SUMMARY_PAGE_READY,
                """
                        {"title":"{{page.title}}","count":{{run.linkCount}},"missing":"{{run.aiProviderNames}}"}
                        """,
                Map.of(
                        "page.title", "Title \"quoted\"",
                        "run.linkCount", 7
                )
        );

        JsonNode json = objectMapper.readTree(rendered);
        assertEquals("Title \"quoted\"", json.path("title").asText());
        assertEquals(7, json.path("count").asInt());
        assertEquals("", json.path("missing").asText());
    }

    @Test
    void rendersPlainTextNotificationTemplates() {
        String rendered = service.render(
                NotificationEventType.SHARE_SUMMARY_PAGE_READY,
                "{{run.taskName}} 已生成分享图：{{page.url}}，共 {{run.linkCount}} 条链接",
                Map.of(
                        "run.taskName", "每日速报",
                        "page.url", "https://example.com/report",
                        "run.linkCount", 12
                )
        );

        assertEquals("每日速报 已生成分享图：https://example.com/report，共 12 条链接", rendered);
    }

    @Test
    void rejectsUnknownPlaceholders() {
        NotificationTemplateService.TemplateValidationException exception = assertThrows(
                NotificationTemplateService.TemplateValidationException.class,
                () -> service.validateTemplate(
                        NotificationEventType.SHARE_SUMMARY_PAGE_READY,
                        "{\"bad\":\"{{run.notExists}}\"}"
                )
        );

        assertEquals("run.notExists", exception.placeholders().get(0));
    }

    @Test
    void allowsTemplatesThatAreNotJson() {
        service.validateTemplate(
                NotificationEventType.SHARE_SUMMARY_PAGE_READY,
                "标题：{{page.title}}\n链接：{{page.url}}"
        );
    }

    @Test
    void rendersChannelBodyWithRenderedMessagePlaceholders() throws Exception {
        String rendered = service.renderChannelBody(
                """
                        {"text":"{{message.body}}","payload":{{message.bodyJson}}}
                        """,
                "{\"count\":7}"
        );

        JsonNode json = objectMapper.readTree(rendered);
        assertEquals("{\"count\":7}", json.path("text").asText());
        assertEquals(7, json.path("payload").path("count").asInt());
    }

    @Test
    void rejectsEventPlaceholdersInChannelBody() {
        NotificationTemplateService.TemplateValidationException exception = assertThrows(
                NotificationTemplateService.TemplateValidationException.class,
                () -> service.validateChannelBodyTemplate("{\"title\":\"{{image.ogTitle}}\"}")
        );

        assertEquals("image.ogTitle", exception.placeholders().get(0));
    }

    @Test
    void exposesSchemasForNewWebhookEvents() {
        Set<String> eventTypes = service.events().stream()
                .map(NotificationTemplateService.EventSchema::eventType)
                .collect(java.util.stream.Collectors.toSet());

        assertTrue(eventTypes.contains("AI_PROVIDER_REQUEST_FAILED"));
        assertTrue(eventTypes.contains("AI_PROVIDER_AUTO_DOWNGRADED"));
        assertTrue(eventTypes.contains("DATA_CRAWL_REQUEST_FAILED"));
        assertTrue(eventTypes.contains("SHARE_SUMMARY_PAGE_READY"));
        assertTrue(eventTypes.contains("SHARE_SUMMARY_PAGE_FAILED"));
        assertTrue(service.schema(NotificationEventType.SHARE_SUMMARY_PAGE_READY).placeholderNames().contains("event.key"));
        for (NotificationEventType eventType : new NotificationEventType[]{
                NotificationEventType.SHARE_SUMMARY_PAGE_READY, NotificationEventType.SHARE_SUMMARY_PAGE_FAILED}) {
            Set<String> names = service.schema(eventType).placeholderNames();
            for (String name : new String[]{"run.id", "run.taskName", "run.windowStartLabel", "page.url", "page.title",
                    "page.coverUrl", "page.coverStatus", "page.narrationUrl", "page.narrationStatus", "error.type", "error.message"}) {
                assertTrue(names.contains(name), eventType + " " + name);
            }
            assertTrue(names.stream().noneMatch(name -> name.startsWith("image.") || name.startsWith("audio.")));
        }
    }

    @Test
    void rendersNewEventPlaceholders() throws Exception {
        String rendered = service.render(
                NotificationEventType.AI_PROVIDER_REQUEST_FAILED,
                """
                        {"event":"{{event.key}}","provider":"{{provider.name}}","count":{{downgrade.failureCount}},"triggered":{{downgrade.triggered}}}
                        """,
                Map.of(
                        "event.key", "AI_PROVIDER_REQUEST_FAILED:1",
                        "provider.name", "OpenAI",
                        "downgrade.failureCount", 2,
                        "downgrade.triggered", false
                )
        );

        JsonNode json = objectMapper.readTree(rendered);
        assertEquals("AI_PROVIDER_REQUEST_FAILED:1", json.path("event").asText());
        assertEquals("OpenAI", json.path("provider").asText());
        assertEquals(2, json.path("count").asInt());
        assertEquals(false, json.path("triggered").asBoolean());
    }

    @Test
    void rejectsCrossEventPlaceholders() {
        NotificationTemplateService.TemplateValidationException exception = assertThrows(
                NotificationTemplateService.TemplateValidationException.class,
                () -> service.validateTemplate(
                        NotificationEventType.DATA_CRAWL_REQUEST_FAILED,
                        "{\"provider\":\"{{provider.name}}\"}"
                )
        );

        assertEquals("provider.name", exception.placeholders().get(0));
    }

    @Test
    void rendersPageFailedPlaceholders() throws Exception {
        String rendered = service.render(
                NotificationEventType.SHARE_SUMMARY_PAGE_FAILED,
                """
                        {"run":"{{run.taskName}}","cover":"{{page.coverStatus}}","error":"{{error.type}} - {{error.message}}"}
                        """,
                Map.of(
                        "run.taskName", "每周分享总结",
                        "page.coverStatus", "FAILED",
                        "error.type", "CoverFailed",
                        "error.message", "封面生成失败"
                )
        );

        JsonNode json = objectMapper.readTree(rendered);
        assertEquals("每周分享总结", json.path("run").asText());
        assertEquals("FAILED", json.path("cover").asText());
        assertEquals("CoverFailed - 封面生成失败", json.path("error").asText());
    }

    @Test
    void rejectsRemovedImagePlaceholdersForPageEvents() {
        NotificationTemplateService.TemplateValidationException exception = assertThrows(
                NotificationTemplateService.TemplateValidationException.class,
                () -> service.validateTemplate(
                        NotificationEventType.SHARE_SUMMARY_PAGE_READY,
                        "{\"bad\":\"{{image.ogShareUrl}}\"}"
                )
        );

        assertEquals("image.ogShareUrl", exception.placeholders().get(0));
    }
}
