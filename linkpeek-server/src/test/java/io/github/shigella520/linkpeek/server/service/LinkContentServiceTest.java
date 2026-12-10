package io.github.shigella520.linkpeek.server.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.shigella520.linkpeek.core.error.UnsupportedPreviewUrlException;
import io.github.shigella520.linkpeek.core.error.UpstreamFetchException;
import io.github.shigella520.linkpeek.core.model.ContentType;
import io.github.shigella520.linkpeek.core.model.PreviewKey;
import io.github.shigella520.linkpeek.core.model.PreviewMetadata;
import io.github.shigella520.linkpeek.core.provider.PreviewProvider;
import io.github.shigella520.linkpeek.server.ai.AiTitleService;
import io.github.shigella520.linkpeek.server.cache.DiskCacheManager;
import io.github.shigella520.linkpeek.server.config.LinkPeekProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LinkContentServiceTest {
    private static final String TOPIC = "https://www.v2ex.com/t/123";

    @TempDir
    private Path tempDir;

    private final ForumProvider provider = new ForumProvider();
    private final AtomicLong clock = new AtomicLong();
    private ExecutorService executor;
    private DiskCacheManager cacheManager;
    private PreviewService previewService;

    @BeforeEach
    void setUp() throws Exception {
        executor = Executors.newFixedThreadPool(2);
        LinkPeekProperties properties = properties(Duration.ofSeconds(5));
        cacheManager = new DiskCacheManager(new ObjectMapper(), properties);
        cacheManager.init();
        previewService = new PreviewService(
                new PreviewProviderRegistry(List.of(provider)),
                cacheManager,
                new AiTitleService(null, null, null, null, null)
        );
    }

    @AfterEach
    void tearDown() {
        provider.release();
        executor.shutdownNow();
    }

    @Test
    void shareUrlIsReadAsTheLinkItWraps() {
        LinkContentService.LinkContent content = service(10).read(
                "https://Preview.Example.com/preview?url=https%3A%2F%2Fwww.v2ex.com%2Ft%2F123%23reply4&style=FUN",
                6000
        );

        assertEquals("forum", content.provider());
        assertEquals(TOPIC, content.canonicalUrl());
        assertEquals("Topic 123", content.title());
        assertTrue(content.rawContent().contains("回帖\n1. 第一条回复"));
    }

    @Test
    void shareUrlOnAnotherHostIsNotUnwrapped() {
        LinkContentService.LinkContentException exception = assertThrows(
                LinkContentService.LinkContentException.class,
                () -> service(10).read("https://evil.example.net/preview?url=https%3A%2F%2Fwww.v2ex.com%2Ft%2F123", 6000)
        );

        assertEquals(LinkContentService.ErrorCode.UNSUPPORTED_URL, exception.code());
        assertEquals(0, provider.resolutions.get());
    }

    @Test
    void shareUrlWithoutTargetIsInvalidAndOtherPathsAreUnsupported() {
        LinkContentService service = service(10);

        assertEquals(LinkContentService.ErrorCode.INVALID_URL, codeOf(() -> service.read("https://preview.example.com/preview?url=", 6000)));
        assertEquals(LinkContentService.ErrorCode.INVALID_URL, codeOf(() -> service.read("https://preview.example.com/preview?url=ftp%3A%2F%2Fx", 6000)));
        assertEquals(LinkContentService.ErrorCode.UNSUPPORTED_URL, codeOf(() -> service.read(
                "https://preview.example.com/dashboard?url=https%3A%2F%2Fwww.v2ex.com%2Ft%2F123", 6000)));
    }

    @Test
    void originalUrlAlwaysGetsEnrichedRepliesEvenWhenBaseContentExists() {
        LinkContentService.LinkContent content = service(10).read(TOPIC + "#reply4", 6000);

        assertFalse(content.cacheHit());
        assertEquals(1, provider.resolutions.get());
        assertEquals(1, provider.enrichments.get());
        assertTrue(content.rawContent().startsWith("原标题\nTopic 123\n\n正文\n主楼正文"));
        assertTrue(content.rawContent().contains("回帖\n1. 第一条回复\n2. 第二条回复"));
        assertFalse(content.truncated());
    }

    @Test
    void missWritesSeparateEnrichedEntryAndLeavesBasePreviewCacheAlone() {
        PreviewService.ResolvedPreview resolved = previewService.prepare(TOPIC);
        PreviewMetadata base = provider.resolve(resolved.sourceUrl());
        cacheManager.storeMetadata(resolved.previewKey(), base);
        provider.resolutions.set(0);

        LinkContentService.LinkContent content = service(10).read(TOPIC, 6000);

        assertFalse(content.cacheHit());
        assertEquals(0, provider.resolutions.get(), "base preview came from the shared cache");
        assertEquals(1, provider.enrichments.get());
        assertEquals(base, cacheManager.getMetadata(resolved.previewKey()).orElseThrow());
        PreviewKey contentKey = LinkContentService.contentKey(resolved.previewKey());
        assertFalse(contentKey.equals(resolved.previewKey()));
        assertTrue(cacheManager.getMetadata(contentKey).orElseThrow().rawContent().contains("回帖"));
    }

    @Test
    void coldReadStoresBaseAndEnrichedEntriesUnderDifferentKeys() {
        service(10).read(TOPIC, 6000);

        PreviewService.ResolvedPreview resolved = previewService.prepare(TOPIC);
        assertFalse(cacheManager.getMetadata(resolved.previewKey()).orElseThrow().rawContent().contains("回帖"));
        assertTrue(cacheManager.getMetadata(LinkContentService.contentKey(resolved.previewKey()))
                .orElseThrow().rawContent().contains("回帖"));
    }

    @Test
    void cachedReadIsACacheHitWithoutUpstreamCallsOrRateLimitTokens() {
        LinkContentService service = service(1);
        service.read(TOPIC, 6000);

        LinkContentService.LinkContent second = service.read("https://preview.example.com/preview?url=" + TOPIC, 6000);
        LinkContentService.LinkContent third = service.read(TOPIC + "?p=2", 6000);

        assertTrue(second.cacheHit());
        assertTrue(third.cacheHit());
        assertEquals(1, provider.resolutions.get());
        assertEquals(1, provider.enrichments.get());
        assertTrue(second.rawContent().contains("回帖"));
    }

    @Test
    void coldFetchesAreLimitedPerSlidingMinute() {
        LinkContentService service = service(2);
        service.read("https://www.v2ex.com/t/1", 6000);
        clock.addAndGet(TimeUnit.SECONDS.toNanos(30));
        service.read("https://www.v2ex.com/t/2", 6000);

        assertEquals(LinkContentService.ErrorCode.RATE_LIMITED, codeOf(() -> service.read("https://www.v2ex.com/t/3", 6000)));
        assertEquals(2, provider.resolutions.get(), "a limited call must not fetch");

        clock.addAndGet(TimeUnit.SECONDS.toNanos(30) - 1);
        assertEquals(LinkContentService.ErrorCode.RATE_LIMITED, codeOf(() -> service.read("https://www.v2ex.com/t/3", 6000)));
        assertTrue(service.read("https://www.v2ex.com/t/1", 6000).cacheHit(), "cached reads are not limited");

        clock.addAndGet(1);
        assertFalse(service.read("https://www.v2ex.com/t/3", 6000).cacheHit());
        assertEquals(3, provider.resolutions.get());
    }

    @Test
    void rawContentIsTruncatedByCodePoints() {
        provider.body.set("😀".repeat(800));
        LinkContentService service = service(10);

        LinkContentService.LinkContent shortRead = service.read(TOPIC, 500);
        LinkContentService.LinkContent fullRead = service.read(TOPIC, 12_000);

        assertTrue(shortRead.truncated());
        assertEquals(500, shortRead.rawContent().codePointCount(0, shortRead.rawContent().length()));
        assertFalse(Character.isHighSurrogate(shortRead.rawContent().charAt(shortRead.rawContent().length() - 1)));
        assertFalse(fullRead.truncated());
        assertTrue(fullRead.rawContent().endsWith("2. 第二条回复"));
    }

    @Test
    void unsupportedAndInvalidUrlsAreRejectedWithoutFetching() {
        LinkContentService service = service(10);

        assertEquals(LinkContentService.ErrorCode.UNSUPPORTED_URL, codeOf(() -> service.read("https://example.com/post/1", 6000)));
        assertEquals(LinkContentService.ErrorCode.UNSUPPORTED_URL, codeOf(() -> service.read("https://www.v2ex.com/go/apple", 6000)));
        assertEquals(LinkContentService.ErrorCode.INVALID_URL, codeOf(() -> service.read("ftp://www.v2ex.com/t/1", 6000)));
        assertEquals(LinkContentService.ErrorCode.INVALID_URL, codeOf(() -> service.read("not a url", 6000)));
        assertEquals(0, provider.resolutions.get());
    }

    @Test
    void upstreamFailureIsReportedAndNothingIsCached() {
        provider.fail.set(true);
        LinkContentService service = service(10);

        assertEquals(LinkContentService.ErrorCode.UPSTREAM_FETCH_FAILED, codeOf(() -> service.read(TOPIC, 6000)));

        PreviewService.ResolvedPreview resolved = previewService.prepare(TOPIC);
        assertTrue(cacheManager.getMetadata(resolved.previewKey()).isEmpty());
        assertTrue(cacheManager.getMetadata(LinkContentService.contentKey(resolved.previewKey())).isEmpty());
    }

    @Test
    void slowUpstreamTimesOutButTheFetchStillFillsTheCache() throws Exception {
        LinkContentService service = new LinkContentService(
                previewService, cacheManager, properties(Duration.ofMillis(200)), executor,
                new ColdFetchRateLimiter(10, clock::get));
        provider.block();

        assertEquals(LinkContentService.ErrorCode.UPSTREAM_FETCH_FAILED, codeOf(() -> service.read(TOPIC, 6000)));

        provider.release();
        PreviewKey contentKey = LinkContentService.contentKey(previewService.prepare(TOPIC).previewKey());
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (cacheManager.getMetadata(contentKey).isEmpty() && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertTrue(service.read(TOPIC, 6000).cacheHit());
        assertEquals(1, provider.resolutions.get());
    }

    @Test
    void concurrentColdReadsOfOneLinkFetchOnce() throws Exception {
        LinkContentService service = service(10);
        ExecutorService callers = Executors.newFixedThreadPool(4);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<CompletableFuture<LinkContentService.LinkContent>> futures = java.util.stream.IntStream.range(0, 4)
                    .mapToObj(ignored -> CompletableFuture.supplyAsync(() -> {
                        try {
                            start.await();
                        } catch (InterruptedException exception) {
                            Thread.currentThread().interrupt();
                        }
                        return service.read(TOPIC, 6000);
                    }, callers))
                    .toList();
            start.countDown();
            for (CompletableFuture<LinkContentService.LinkContent> future : futures) {
                assertTrue(future.get(5, TimeUnit.SECONDS).rawContent().contains("回帖"));
            }
        } finally {
            callers.shutdownNow();
        }

        assertEquals(1, provider.resolutions.get());
        assertEquals(1, provider.enrichments.get());
    }

    private LinkContentService service(int coldFetchPerMinute) {
        return new LinkContentService(
                previewService,
                cacheManager,
                properties(Duration.ofSeconds(5)),
                executor,
                new ColdFetchRateLimiter(coldFetchPerMinute, clock::get)
        );
    }

    private LinkPeekProperties properties(Duration readTimeout) {
        LinkPeekProperties properties = new LinkPeekProperties();
        properties.setBaseUrl("https://preview.example.com");
        properties.setCacheDir(tempDir);
        properties.setCacheTtlSeconds(3600);
        properties.setCacheMaxSizeGb(1);
        properties.getMcp().setReadTimeout(readTimeout);
        return properties;
    }

    private static LinkContentService.ErrorCode codeOf(Runnable call) {
        return assertThrows(LinkContentService.LinkContentException.class, call::run).code();
    }

    /** Behaves like the V2EX provider: the base preview has the main post, enrichment adds the replies. */
    private static final class ForumProvider implements PreviewProvider {
        private static final Pattern TOPIC_PATH = Pattern.compile("^/t/(\\d+)");

        private final AtomicInteger resolutions = new AtomicInteger();
        private final AtomicInteger enrichments = new AtomicInteger();
        private final AtomicReference<String> body = new AtomicReference<>("主楼正文");
        private final java.util.concurrent.atomic.AtomicBoolean fail = new java.util.concurrent.atomic.AtomicBoolean();
        private final AtomicReference<CountDownLatch> gate = new AtomicReference<>();

        void block() {
            gate.set(new CountDownLatch(1));
        }

        void release() {
            CountDownLatch latch = gate.get();
            if (latch != null) {
                latch.countDown();
            }
        }

        @Override
        public String getId() {
            return "forum";
        }

        @Override
        public boolean supports(URI sourceUrl) {
            return "www.v2ex.com".equals(sourceUrl.getHost());
        }

        @Override
        public URI canonicalize(URI sourceUrl) {
            Matcher matcher = TOPIC_PATH.matcher(sourceUrl.getPath());
            if (!matcher.find()) {
                throw new UnsupportedPreviewUrlException("Only topic URLs are supported.");
            }
            return URI.create("https://www.v2ex.com/t/" + matcher.group(1));
        }

        @Override
        public PreviewMetadata resolve(URI sourceUrl) {
            resolutions.incrementAndGet();
            CountDownLatch latch = gate.get();
            if (latch != null) {
                try {
                    latch.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                }
            }
            if (fail.get()) {
                throw new UpstreamFetchException("Upstream returned HTTP 503");
            }
            URI canonical = canonicalize(sourceUrl);
            String title = "Topic " + canonical.getPath().substring(3);
            return new PreviewMetadata(
                    sourceUrl.toString(),
                    canonical.toString(),
                    getId(),
                    title,
                    "Topic description",
                    "V2EX",
                    "generated://forum/title-card",
                    1200,
                    630,
                    ContentType.ARTICLE,
                    "原标题\n" + title + "\n\n正文\n" + body.get()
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
                    metadata.rawContent() + "\n\n回帖\n1. 第一条回复\n2. 第二条回复"
            );
        }
    }
}
