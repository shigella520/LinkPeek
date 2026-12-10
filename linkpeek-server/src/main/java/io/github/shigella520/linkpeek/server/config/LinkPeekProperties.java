package io.github.shigella520.linkpeek.server.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

@ConfigurationProperties(prefix = "linkpeek")
public class LinkPeekProperties {
    private String baseUrl = "http://localhost:8080";
    private String webIconPath;
    private Path cacheDir = Path.of("/data/cache");
    private Path statsDbPath = Path.of("/data/stats/linkpeek.db");
    private long cacheTtlSeconds = 86400;
    private double cacheMaxSizeGb = 10.0;
    private int statsRetentionDays = 180;
    private Duration statsEventDedupeTtl = Duration.ofMinutes(2);
    private int statsEventDedupeMaxEntries = 10_000;
    private String statsAdminPassword;
    private Path serviceLogPath = Path.of("/data/logs/linkpeek.log");
    private Duration downloadTimeout = Duration.ofSeconds(120);
    private String adminCookieSecure = "auto";
    private String logLevel = "INFO";
    private int videoMaxQuality = 480;
    private boolean previewWarmupEnabled = true;
    private int previewWarmupThreads = 2;
    private int previewWarmupQueueCapacity = 64;
    private List<String> webhookAllowedPrivateHosts = List.of();
    private List<String> crawlerSignatures = List.of(
            "facebookexternalhit",
            "Facebot",
            "Twitterbot",
            "Applebot",
            "BubblePilot-LinkPreview"
    );
    private Mcp mcp = new Mcp();

    public String getAdminCookieSecure() {
        return adminCookieSecure;
    }

    public void setAdminCookieSecure(String adminCookieSecure) {
        this.adminCookieSecure = adminCookieSecure;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getWebIconPath() {
        return webIconPath;
    }

    public void setWebIconPath(String webIconPath) {
        this.webIconPath = webIconPath;
    }

    public Path getCacheDir() {
        return cacheDir;
    }

    public void setCacheDir(Path cacheDir) {
        this.cacheDir = cacheDir;
    }

    public long getCacheTtlSeconds() {
        return cacheTtlSeconds;
    }

    public void setCacheTtlSeconds(long cacheTtlSeconds) {
        this.cacheTtlSeconds = cacheTtlSeconds;
    }

    public Path getStatsDbPath() {
        return statsDbPath;
    }

    public void setStatsDbPath(Path statsDbPath) {
        this.statsDbPath = statsDbPath;
    }

    public double getCacheMaxSizeGb() {
        return cacheMaxSizeGb;
    }

    public void setCacheMaxSizeGb(double cacheMaxSizeGb) {
        this.cacheMaxSizeGb = cacheMaxSizeGb;
    }

    public int getStatsRetentionDays() {
        return statsRetentionDays;
    }

    public void setStatsRetentionDays(int statsRetentionDays) {
        this.statsRetentionDays = statsRetentionDays;
    }

    public Duration getStatsEventDedupeTtl() {
        return statsEventDedupeTtl;
    }

    public void setStatsEventDedupeTtl(Duration statsEventDedupeTtl) {
        this.statsEventDedupeTtl = statsEventDedupeTtl;
    }

    public int getStatsEventDedupeMaxEntries() {
        return statsEventDedupeMaxEntries;
    }

    public void setStatsEventDedupeMaxEntries(int statsEventDedupeMaxEntries) {
        this.statsEventDedupeMaxEntries = statsEventDedupeMaxEntries;
    }

    public String getStatsAdminPassword() {
        return statsAdminPassword;
    }

    public void setStatsAdminPassword(String statsAdminPassword) {
        this.statsAdminPassword = statsAdminPassword;
    }

    public Path getServiceLogPath() {
        return serviceLogPath;
    }

    public void setServiceLogPath(Path serviceLogPath) {
        this.serviceLogPath = serviceLogPath;
    }

    public Duration getDownloadTimeout() {
        return downloadTimeout;
    }

    public void setDownloadTimeout(Duration downloadTimeout) {
        this.downloadTimeout = downloadTimeout;
    }

    public String getLogLevel() {
        return logLevel;
    }

    public void setLogLevel(String logLevel) {
        this.logLevel = logLevel;
    }

    public int getVideoMaxQuality() {
        return videoMaxQuality;
    }

    public void setVideoMaxQuality(int videoMaxQuality) {
        this.videoMaxQuality = videoMaxQuality;
    }

    public boolean isPreviewWarmupEnabled() {
        return previewWarmupEnabled;
    }

    public void setPreviewWarmupEnabled(boolean previewWarmupEnabled) {
        this.previewWarmupEnabled = previewWarmupEnabled;
    }

    public int getPreviewWarmupThreads() {
        return previewWarmupThreads;
    }

    public void setPreviewWarmupThreads(int previewWarmupThreads) {
        this.previewWarmupThreads = previewWarmupThreads;
    }

    public int getPreviewWarmupQueueCapacity() {
        return previewWarmupQueueCapacity;
    }

    public void setPreviewWarmupQueueCapacity(int previewWarmupQueueCapacity) {
        this.previewWarmupQueueCapacity = previewWarmupQueueCapacity;
    }

    public List<String> getCrawlerSignatures() {
        return crawlerSignatures;
    }

    public List<String> getWebhookAllowedPrivateHosts() {
        return webhookAllowedPrivateHosts;
    }

    public void setWebhookAllowedPrivateHosts(List<String> webhookAllowedPrivateHosts) {
        this.webhookAllowedPrivateHosts = webhookAllowedPrivateHosts == null ? List.of() : webhookAllowedPrivateHosts;
    }

    public void setCrawlerSignatures(List<String> crawlerSignatures) {
        this.crawlerSignatures = crawlerSignatures;
    }

    public Mcp getMcp() {
        return mcp;
    }

    public void setMcp(Mcp mcp) {
        this.mcp = mcp == null ? new Mcp() : mcp;
    }

    /** Read-only MCP endpoint for LAN callers such as BubblePilot. An empty token disables it. */
    public static class Mcp {
        private String token = "";
        private int coldFetchPerMinute = 8;
        private Duration readTimeout = Duration.ofSeconds(25);

        public String getToken() {
            return token;
        }

        public void setToken(String token) {
            this.token = token == null ? "" : token.strip();
        }

        public int getColdFetchPerMinute() {
            return coldFetchPerMinute;
        }

        public void setColdFetchPerMinute(int coldFetchPerMinute) {
            this.coldFetchPerMinute = coldFetchPerMinute;
        }

        public Duration getReadTimeout() {
            return readTimeout;
        }

        public void setReadTimeout(Duration readTimeout) {
            this.readTimeout = readTimeout;
        }
    }
}
