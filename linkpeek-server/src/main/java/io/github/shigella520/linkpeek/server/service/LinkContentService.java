package io.github.shigella520.linkpeek.server.service;

import io.github.shigella520.linkpeek.core.error.InvalidPreviewUrlException;
import io.github.shigella520.linkpeek.core.error.PreviewException;
import io.github.shigella520.linkpeek.core.error.UnsupportedPreviewUrlException;
import io.github.shigella520.linkpeek.core.model.PreviewKey;
import io.github.shigella520.linkpeek.core.model.PreviewMetadata;
import io.github.shigella520.linkpeek.server.cache.DiskCacheManager;
import io.github.shigella520.linkpeek.server.config.LinkPeekProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Reads the text of a supported link for machine callers (the MCP {@code read_link_content} tool).
 * Unlike {@code /preview} it never records statistics, never generates AI titles and never touches share
 * summaries. It always applies the provider's {@code enrichForAiTitle} step, because some providers (V2EX,
 * LINUX DO) only add replies there, and caches that enriched metadata under its own key so the base preview
 * cache entry stays exactly what previews wrote.
 */
@Service
public class LinkContentService {
    public static final int MIN_MAX_CHARS = 500;
    public static final int MAX_MAX_CHARS = 12_000;
    public static final int DEFAULT_MAX_CHARS = 6_000;

    private static final Logger log = LoggerFactory.getLogger(LinkContentService.class);
    private static final String CONTENT_KEY_SUFFIX = "\nlinkpeek-content=enriched-v1";

    private final PreviewService previewService;
    private final DiskCacheManager cacheManager;
    private final ExecutorService fetchExecutor;
    private final ColdFetchRateLimiter rateLimiter;
    private final Duration readTimeout;
    private final String shareHost;
    private final String sharePath;
    private final KeyedLocks contentLocks = new KeyedLocks();

    @Autowired
    public LinkContentService(
            PreviewService previewService,
            DiskCacheManager cacheManager,
            LinkPeekProperties properties,
            @Qualifier("linkContentExecutor") ExecutorService fetchExecutor
    ) {
        this(previewService, cacheManager, properties, fetchExecutor,
                new ColdFetchRateLimiter(properties.getMcp().getColdFetchPerMinute()));
    }

    LinkContentService(
            PreviewService previewService,
            DiskCacheManager cacheManager,
            LinkPeekProperties properties,
            ExecutorService fetchExecutor,
            ColdFetchRateLimiter rateLimiter
    ) {
        this.previewService = previewService;
        this.cacheManager = cacheManager;
        this.fetchExecutor = fetchExecutor;
        this.rateLimiter = rateLimiter;
        Duration timeout = properties.getMcp().getReadTimeout();
        this.readTimeout = timeout == null || timeout.isNegative() || timeout.isZero() ? Duration.ofSeconds(25) : timeout;
        URI baseUrl = parseBaseUrl(properties.getBaseUrl());
        this.shareHost = baseUrl == null ? null : baseUrl.getHost();
        this.sharePath = baseUrl == null ? null : stripTrailingSlash(baseUrl.getRawPath()) + "/preview";
    }

    /** Cache key of the enriched metadata, derived from (and never equal to) the base preview key. */
    public static PreviewKey contentKey(PreviewKey previewKey) {
        return PreviewKey.fromStableValue(previewKey.value() + CONTENT_KEY_SUFFIX);
    }

    public LinkContent read(String url, int maxChars) {
        String target = unwrapShareUrl(url);
        PreviewService.ResolvedPreview resolved;
        try {
            resolved = previewService.prepare(target);
        } catch (InvalidPreviewUrlException exception) {
            throw new LinkContentException(ErrorCode.INVALID_URL, null, null);
        } catch (UnsupportedPreviewUrlException exception) {
            throw new LinkContentException(ErrorCode.UNSUPPORTED_URL, null, null);
        } catch (PreviewException exception) {
            // Only short links (b23.tv) touch the network while canonicalizing.
            log.warn("link_content_prepare_failed message={}", exception.getMessage());
            throw new LinkContentException(ErrorCode.UPSTREAM_FETCH_FAILED, null, null);
        }

        String previewKey = resolved.previewKey().value();
        String providerId = resolved.provider().getId();
        PreviewKey contentKey = contentKey(resolved.previewKey());
        Optional<PreviewMetadata> cached = cacheManager.getMetadata(contentKey);
        if (cached.isPresent()) {
            return toContent(previewKey, cached.get(), true, maxChars);
        }

        if (!rateLimiter.tryAcquire()) {
            throw new LinkContentException(ErrorCode.RATE_LIMITED, previewKey, providerId);
        }
        Future<Loaded> future;
        try {
            future = fetchExecutor.submit(() -> loadEnriched(resolved, contentKey));
        } catch (RejectedExecutionException exception) {
            throw new LinkContentException(ErrorCode.RATE_LIMITED, previewKey, providerId);
        }
        try {
            Loaded loaded = future.get(readTimeout.toMillis(), TimeUnit.MILLISECONDS);
            return toContent(previewKey, loaded.metadata(), loaded.cacheHit(), maxChars);
        } catch (TimeoutException exception) {
            // Not cancelled on purpose: the fetch keeps running, fills the cache and releases its lock.
            log.warn("link_content_timeout previewKey={} provider={} timeoutMs={}", previewKey, providerId, readTimeout.toMillis());
            throw new LinkContentException(ErrorCode.UPSTREAM_FETCH_FAILED, previewKey, providerId);
        } catch (ExecutionException exception) {
            Throwable cause = exception.getCause() == null ? exception : exception.getCause();
            if (cause instanceof UnsupportedPreviewUrlException) {
                throw new LinkContentException(ErrorCode.UNSUPPORTED_URL, previewKey, providerId);
            }
            log.warn("link_content_fetch_failed previewKey={} provider={} error={} message={}",
                    previewKey, providerId, cause.getClass().getSimpleName(), cause.getMessage());
            throw new LinkContentException(ErrorCode.UPSTREAM_FETCH_FAILED, previewKey, providerId);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new LinkContentException(ErrorCode.UPSTREAM_FETCH_FAILED, previewKey, providerId);
        }
    }

    /**
     * A LinkPeek share link ({@code <base-url host>/preview?url=...}) is read as the link it wraps; other
     * query parameters such as {@code style} are ignored. Any other URL is returned unchanged.
     */
    String unwrapShareUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new LinkContentException(ErrorCode.INVALID_URL, null, null);
        }
        String url = rawUrl.strip();
        URI uri;
        try {
            uri = new URI(url);
        } catch (URISyntaxException exception) {
            throw new LinkContentException(ErrorCode.INVALID_URL, null, null);
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (shareHost == null
                || !("http".equals(scheme) || "https".equals(scheme))
                || uri.getHost() == null
                || !shareHost.equalsIgnoreCase(uri.getHost())
                || !sharePath.equals(uri.getRawPath())
                || uri.getRawQuery() == null) {
            return url;
        }
        for (String pair : uri.getRawQuery().split("&")) {
            int separator = pair.indexOf('=');
            String name = separator < 0 ? pair : pair.substring(0, separator);
            if (!"url".equals(decode(name))) {
                continue;
            }
            String value = separator < 0 ? "" : decode(pair.substring(separator + 1)).strip();
            if (value.isEmpty()) {
                throw new LinkContentException(ErrorCode.INVALID_URL, null, null);
            }
            return value;
        }
        return url;
    }

    private Loaded loadEnriched(PreviewService.ResolvedPreview resolved, PreviewKey contentKey) {
        try (KeyedLocks.Handle ignored = contentLocks.lock(contentKey.value())) {
            Optional<PreviewMetadata> cached = cacheManager.getMetadata(contentKey);
            if (cached.isPresent()) {
                return new Loaded(cached.get(), true);
            }
            PreviewMetadata base = previewService.loadBasePreview(resolved).metadata();
            PreviewMetadata enriched = resolved.provider().enrichForAiTitle(base, resolved.sourceUrl());
            if (enriched == null) {
                enriched = base;
            }
            cacheManager.storeMetadata(contentKey, enriched);
            return new Loaded(enriched, false);
        }
    }

    private static LinkContent toContent(String previewKey, PreviewMetadata metadata, boolean cacheHit, int maxChars) {
        int limit = Math.max(MIN_MAX_CHARS, Math.min(MAX_MAX_CHARS, maxChars));
        String rawContent = metadata.rawContent();
        boolean truncated = false;
        if (rawContent.codePointCount(0, rawContent.length()) > limit) {
            rawContent = rawContent.substring(0, rawContent.offsetByCodePoints(0, limit));
            truncated = true;
        }
        return new LinkContent(
                previewKey,
                metadata.providerId(),
                metadata.siteName(),
                metadata.canonicalUrl(),
                metadata.title(),
                metadata.description(),
                rawContent,
                truncated,
                cacheHit
        );
    }

    private static String decode(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException exception) {
            throw new LinkContentException(ErrorCode.INVALID_URL, null, null);
        }
    }

    private static URI parseBaseUrl(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return null;
        }
        try {
            URI uri = new URI(baseUrl.strip());
            return uri.getHost() == null ? null : uri;
        } catch (URISyntaxException exception) {
            return null;
        }
    }

    private static String stripTrailingSlash(String path) {
        if (path == null) {
            return "";
        }
        String value = path;
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }

    private record Loaded(PreviewMetadata metadata, boolean cacheHit) {
    }

    public record LinkContent(
            String previewKey,
            String provider,
            String siteName,
            String canonicalUrl,
            String title,
            String description,
            String rawContent,
            boolean truncated,
            boolean cacheHit
    ) {
    }

    public enum ErrorCode {
        INVALID_URL,
        UNSUPPORTED_URL,
        RATE_LIMITED,
        UPSTREAM_FETCH_FAILED
    }

    /** Carries only a code (and log context); callers build their own user-facing text. */
    public static final class LinkContentException extends RuntimeException {
        private final ErrorCode code;
        private final String previewKey;
        private final String providerId;

        LinkContentException(ErrorCode code, String previewKey, String providerId) {
            super(code.name(), null, false, false);
            this.code = code;
            this.previewKey = previewKey;
            this.providerId = providerId;
        }

        public ErrorCode code() {
            return code;
        }

        public String previewKey() {
            return previewKey;
        }

        public String providerId() {
            return providerId;
        }
    }
}
