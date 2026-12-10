package io.github.shigella520.linkpeek.server.admin.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * ParrotBox connection settings, stored in {@code provider_config} under provider id {@value #PROVIDER_ID}.
 * The API key is write-only: responses only say whether one is configured, and saving an empty key
 * keeps the stored one. The generic provider config endpoints never read or write these values.
 */
@Service
public class ParrotBoxConfigService {
    public static final String PROVIDER_ID = "parrotbox";
    static final String BASE_URL = "base_url";
    static final String API_KEY = "api_key";
    static final String AUTO_PUBLISH = "auto_publish";
    static final String IMAGE_STYLE = "image_style";
    static final int MAX_IMAGE_STYLE_LENGTH = 500;
    private static final Logger log = LoggerFactory.getLogger(ParrotBoxConfigService.class);

    private final ProviderConfigService providerConfigService;
    private final ParrotBoxClient client;

    public ParrotBoxConfigService(ProviderConfigService providerConfigService, ParrotBoxClient client) {
        this.providerConfigService = providerConfigService;
        this.client = client;
    }

    public Settings settings() {
        Map<String, String> values = providerConfigService.providerConfigs(PROVIDER_ID);
        String autoPublish = values.get(AUTO_PUBLISH);
        return new Settings(
                strip(values.get(BASE_URL)),
                strip(values.get(API_KEY)),
                autoPublish == null || !"false".equalsIgnoreCase(autoPublish.strip()),
                strip(values.get(IMAGE_STYLE))
        );
    }

    public ConfigResponse config() {
        return ConfigResponse.from(settings());
    }

    public ConfigResponse save(ConfigRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("ParrotBox 配置不能为空。");
        }
        Settings current = settings();
        String baseUrl = normalizeBaseUrl(request.baseUrl());
        String imageStyle = strip(request.imageStyle());
        if (imageStyle.length() > MAX_IMAGE_STYLE_LENGTH) {
            throw new IllegalArgumentException("封面风格不能超过 " + MAX_IMAGE_STYLE_LENGTH + " 个字符。");
        }
        Map<String, String> values = new LinkedHashMap<>();
        values.put(BASE_URL, baseUrl);
        String apiKey = strip(request.apiKey());
        values.put(API_KEY, StringUtils.hasText(apiKey) ? apiKey : current.apiKey());
        values.put(AUTO_PUBLISH, Boolean.toString(request.autoPublish() == null ? current.autoPublish() : request.autoPublish()));
        values.put(IMAGE_STYLE, imageStyle);
        providerConfigService.saveProviderConfigs(PROVIDER_ID, values);
        log.info("parrotbox_config_saved baseUrlConfigured={} apiKeyConfigured={} autoPublish={}",
                StringUtils.hasText(baseUrl), StringUtils.hasText(values.get(API_KEY)), values.get(AUTO_PUBLISH));
        return config();
    }

    /**
     * Lists one page with the given address and key, falling back to the saved values for blank
     * fields, so unsaved form values can be tried. Never returns the key.
     */
    public TestResponse test(ConfigRequest request) {
        Settings current = settings();
        long startedAt = System.nanoTime();
        try {
            String baseUrl = request == null || !StringUtils.hasText(request.baseUrl())
                    ? current.baseUrl()
                    : normalizeBaseUrl(request.baseUrl());
            String apiKey = request == null || !StringUtils.hasText(request.apiKey()) ? current.apiKey() : strip(request.apiKey());
            if (!StringUtils.hasText(baseUrl) || !StringUtils.hasText(apiKey)) {
                return new TestResponse(false, "请先填写 ParrotBox 地址和 API Key。", 0);
            }
            client.checkConnection(new ParrotBoxClient.Connection(baseUrl, apiKey));
            return new TestResponse(true, "连接成功。", elapsedMillis(startedAt));
        } catch (IllegalArgumentException exception) {
            return new TestResponse(false, exception.getMessage(), elapsedMillis(startedAt));
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return new TestResponse(false, "连接测试被中断。", elapsedMillis(startedAt));
        } catch (IOException exception) {
            log.info("parrotbox_connection_test_failed errorType={}", exception.getClass().getSimpleName());
            return new TestResponse(false, connectionError(exception), elapsedMillis(startedAt));
        }
    }

    static String connectionError(IOException exception) {
        if (exception instanceof ParrotBoxClient.ParrotBoxException parrotBoxException) {
            return switch (parrotBoxException.statusCode()) {
                case 401, 403 -> "API Key 无效或没有权限（HTTP " + parrotBoxException.statusCode() + "）。";
                case 404 -> "地址可访问，但没有找到 ParrotBox API（HTTP 404），请检查地址。";
                default -> parrotBoxException.getMessage();
            };
        }
        if (exception instanceof java.net.http.HttpTimeoutException) {
            return "连接 ParrotBox 超时。";
        }
        if (exception instanceof java.net.ConnectException) {
            return "无法连接 ParrotBox，请检查地址和端口。";
        }
        String message = ShareSummaryAssetErrors.firstErrorMessage(exception);
        return "连接 ParrotBox 失败：" + (StringUtils.hasText(message) ? limit(message) : exception.getClass().getSimpleName());
    }

    static String normalizeBaseUrl(String value) {
        String stripped = strip(value);
        if (stripped.isEmpty()) {
            return "";
        }
        URI uri;
        try {
            uri = URI.create(stripped);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("ParrotBox 地址必须是合法的 http 或 https URL。", exception);
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!(scheme.equals("http") || scheme.equals("https")) || !StringUtils.hasText(uri.getHost())) {
            throw new IllegalArgumentException("ParrotBox 地址必须是合法的 http 或 https URL。");
        }
        if (uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("ParrotBox 地址不能包含账号、查询参数或锚点。");
        }
        while (stripped.endsWith("/")) {
            stripped = stripped.substring(0, stripped.length() - 1);
        }
        return stripped;
    }

    private static String strip(String value) {
        return value == null ? "" : value.strip();
    }

    private static String limit(String value) {
        String stripped = value.strip();
        return stripped.length() <= 200 ? stripped : stripped.substring(0, 200);
    }

    private static long elapsedMillis(long startedAt) {
        return (System.nanoTime() - startedAt) / 1_000_000;
    }

    /** Effective settings; {@link #configured()} needs both an address and a key. */
    public record Settings(String baseUrl, String apiKey, boolean autoPublish, String imageStyle) {
        public boolean configured() {
            return StringUtils.hasText(baseUrl) && StringUtils.hasText(apiKey);
        }

        public ParrotBoxClient.Connection connection() {
            return new ParrotBoxClient.Connection(baseUrl, apiKey);
        }

        @Override
        public String toString() {
            return "Settings[baseUrl=" + baseUrl + ", autoPublish=" + autoPublish + "]";
        }
    }

    public record ConfigRequest(String baseUrl, String apiKey, Boolean autoPublish, String imageStyle) {
        @Override
        public String toString() {
            return "ConfigRequest[baseUrl=" + baseUrl + ", autoPublish=" + autoPublish + "]";
        }
    }

    public record ConfigResponse(String baseUrl, boolean apiKeyConfigured, boolean autoPublish, String imageStyle,
                                 boolean configured) {
        static ConfigResponse from(Settings settings) {
            return new ConfigResponse(settings.baseUrl(), StringUtils.hasText(settings.apiKey()), settings.autoPublish(),
                    settings.imageStyle(), settings.configured());
        }
    }

    public record TestResponse(boolean success, String message, long durationMs) {
    }
}
