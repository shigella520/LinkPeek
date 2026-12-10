package io.github.shigella520.linkpeek.server.admin.service;

import io.github.shigella520.linkpeek.server.admin.model.NotificationDeliveryRecord;
import io.github.shigella520.linkpeek.server.admin.model.NotificationEventType;
import io.github.shigella520.linkpeek.server.admin.model.ShareSummaryRunRecord;
import io.github.shigella520.linkpeek.server.admin.persistence.NotificationMapper;
import io.github.shigella520.linkpeek.server.ai.AiProviderAutoDowngradedEvent;
import io.github.shigella520.linkpeek.server.ai.AiProviderRequestFailedEvent;
import io.github.shigella520.linkpeek.server.config.LinkPeekProperties;
import io.github.shigella520.linkpeek.server.notification.DataCrawlRequestFailedEvent;
import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;
import java.util.concurrent.ExecutorService;

import static io.github.shigella520.linkpeek.server.admin.service.NotificationTestFixtures.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NotificationEventPublisherTest {
    @Test
    void publishesShareSummaryPageReadyDeliveryWithPagePlaceholders() {
        NotificationMapper mapper = mapperForPublish(
                NotificationEventType.SHARE_SUMMARY_PAGE_READY,
                "{{run.taskName}} #{{run.id}} {{page.title}} {{page.url}} {{page.coverStatus}} {{page.coverUrl}} {{page.narrationStatus}} [{{error.message}}]"
        );
        NotificationEventPublisher service = publisher(mapper);

        service.publishShareSummaryPageReady(publishedRun(), "", "");

        NotificationDeliveryRecord delivery = insertedDelivery(mapper);
        assertEquals("SHARE_SUMMARY_PAGE_READY", delivery.getEventType());
        assertEquals("SHARE_SUMMARY_PAGE_READY:12:1770000100000", delivery.getEventKey());
        assertEquals("每周分享总结 #12 LinkPeek - 2026年第06周周报 https://parrotbox.example.test/p/page-token READY "
                + "https://parrotbox.example.test/p/page-token/cover.png?v=1 READY []", delivery.getRequestBody());
    }

    @Test
    void publishesShareSummaryPageFailedDeliveryWithFallbackError() {
        NotificationMapper mapper = mapperForPublish(
                NotificationEventType.SHARE_SUMMARY_PAGE_FAILED,
                "{{page.status}} {{error.type}} {{error.message}}"
        );
        NotificationEventPublisher service = publisher(mapper);
        ShareSummaryRunRecord run = publishedRun();
        run.setPageStatus("FAILED");

        service.publishShareSummaryPageFailed(run, "", "");

        NotificationDeliveryRecord delivery = insertedDelivery(mapper);
        assertEquals("SHARE_SUMMARY_PAGE_FAILED:12:1770000100000", delivery.getEventKey());
        assertEquals("FAILED ShareSummaryPublishException Share page publishing failed.", delivery.getRequestBody());
    }

    @Test
    void pageEventsHonourShareSummaryTaskFilters() {
        NotificationMapper mapper = mapperForPublish(NotificationEventType.SHARE_SUMMARY_PAGE_FAILED, "{{run.id}}");
        mapper.selectEnabledTasksByEventType("SHARE_SUMMARY_PAGE_FAILED").get(0)
                .setFiltersJson("{\"periodTypes\":[\"DAILY\"],\"triggerTypes\":[],\"shareSummaryTaskIds\":[]}");
        NotificationEventPublisher service = publisher(mapper);

        service.publishShareSummaryPageFailed(publishedRun(), "CoverFailed", "封面生成失败");

        org.mockito.Mockito.verify(mapper, org.mockito.Mockito.never()).insertDelivery(org.mockito.ArgumentMatchers.any());
    }

    private static ShareSummaryRunRecord publishedRun() {
        ShareSummaryRunRecord run = shareSummaryRun();
        run.setShareTitle("LinkPeek - 2026年第06周周报");
        run.setPageId("page-token");
        run.setPageUrl("https://parrotbox.example.test/p/page-token");
        run.setPageStatus("READY");
        run.setCoverStatus("READY");
        run.setCoverUrl("https://parrotbox.example.test/p/page-token/cover.png?v=1");
        run.setNarrationStatus("READY");
        run.setNarrationUrl("https://parrotbox.example.test/p/page-token/audio.mp3?v=1");
        run.setPublishRequestedAt(1770000100000L);
        return run;
    }

    @Test
    void fallsBackEmptyErrorMessages() {
        NotificationMapper mapper = mapperForPublish(
                NotificationEventType.DATA_CRAWL_REQUEST_FAILED,
                "{{error.type}} {{error.message}}"
        );
        NotificationEventPublisher service = publisher(mapper);

        service.publishDataCrawlRequestFailed(new DataCrawlRequestFailedEvent(
                "preview-key",
                "bilibili",
                "https://example.com/source",
                "https://example.com/canonical",
                "CRAWLER",
                502,
                789,
                "FUN",
                "UPSTREAM_ERROR",
                "",
                ""
        ));

        NotificationDeliveryRecord delivery = insertedDelivery(mapper);
        assertTrue(delivery.getRequestBody().contains("DataCrawlException Data crawl request failed."));
    }

    @Test
    void publishesAiProviderRequestFailedDelivery() {
        NotificationMapper mapper = mapperForPublish(
                NotificationEventType.AI_PROVIDER_REQUEST_FAILED,
                "Provider {{provider.name}} failed {{request.operation}} {{error.type}} {{downgrade.failureCount}}/{{downgrade.failureThreshold}}"
        );
        NotificationEventPublisher service = publisher(mapper);

        service.publishAiProviderRequestFailed(new AiProviderRequestFailedEvent(
                provider(7L),
                "AI_TITLE",
                123,
                "IOException",
                "upstream failed",
                true,
                2,
                3,
                false
        ));

        NotificationDeliveryRecord delivery = insertedDelivery(mapper);
        assertEquals("AI_PROVIDER_REQUEST_FAILED", delivery.getEventType());
        assertTrue(delivery.getRequestBody().contains("Provider OpenAI failed AI_TITLE IOException 2/3"));
    }

    @Test
    void publishesAiProviderAutoDowngradedDelivery() {
        NotificationMapper mapper = mapperForPublish(
                NotificationEventType.AI_PROVIDER_AUTO_DOWNGRADED,
                "{{provider.name}} moved {{downgrade.oldSortOrder}} -> {{downgrade.newSortOrder}} lowest={{downgrade.alreadyLowest}}"
        );
        NotificationEventPublisher service = publisher(mapper);

        service.publishAiProviderAutoDowngraded(new AiProviderAutoDowngradedEvent(
                provider(7L),
                "SHARE_SUMMARY",
                456,
                "IllegalStateException",
                "empty summary",
                3,
                3,
                100,
                300,
                false,
                3
        ));

        NotificationDeliveryRecord delivery = insertedDelivery(mapper);
        assertEquals("AI_PROVIDER_AUTO_DOWNGRADED", delivery.getEventType());
        assertTrue(delivery.getRequestBody().contains("OpenAI moved 100 -> 300 lowest=false"));
    }

    @Test
    void publishesDataCrawlRequestFailedDelivery() {
        NotificationMapper mapper = mapperForPublish(
                NotificationEventType.DATA_CRAWL_REQUEST_FAILED,
                "Crawl {{preview.providerId}} {{preview.previewKey}} {{request.httpStatus}} {{error.code}}"
        );
        NotificationEventPublisher service = publisher(mapper);

        service.publishDataCrawlRequestFailed(new DataCrawlRequestFailedEvent(
                "preview-key",
                "bilibili",
                "https://example.com/source",
                "https://example.com/canonical",
                "CRAWLER",
                502,
                789,
                "FUN",
                "UPSTREAM_ERROR",
                "UpstreamFetchException",
                "bad gateway"
        ));

        NotificationDeliveryRecord delivery = insertedDelivery(mapper);
        assertEquals("DATA_CRAWL_REQUEST_FAILED", delivery.getEventType());
        assertTrue(delivery.getRequestBody().contains("Crawl bilibili preview-key 502 UPSTREAM_ERROR"));
    }

    private NotificationEventPublisher publisher(NotificationMapper mapper) {
        ExecutorService executor = directExecutor();
        LinkPeekProperties properties = new LinkPeekProperties();
        return new NotificationEventPublisher(
                mapper,
                new NotificationTemplateService(OBJECT_MAPPER),
                OBJECT_MAPPER,
                deliveryService(mapper, executor, HttpClient.newHttpClient(), properties),
                executor,
                properties,
                CLOCK
        );
    }
}
