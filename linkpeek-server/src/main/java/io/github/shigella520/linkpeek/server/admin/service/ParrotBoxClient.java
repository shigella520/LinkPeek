package io.github.shigella520.linkpeek.server.admin.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Minimal client for the ParrotBox page API ({@code /api/v1/pages}). The base URL and key are
 * admin configuration, so private (LAN) addresses are allowed; responses are still untrusted:
 * page ids are checked before they are put into a path and only http(s) URLs are accepted.
 */
@Component
public class ParrotBoxClient {
    /** ParrotBox caps {@code wait_seconds} at 170. */
    public static final int MAX_WAIT_SECONDS = 170;
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration WAIT_MARGIN = Duration.ofSeconds(30);
    private static final Pattern PAGE_ID = Pattern.compile("[A-Za-z0-9_-]{1,128}");
    private static final int MAX_ERROR_LENGTH = 300;

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    public ParrotBoxClient(@Qualifier("parrotBoxHttpClient") HttpClient httpClient, ObjectMapper objectMapper) {
        this.httpClient = httpClient;
        this.objectMapper = objectMapper;
    }

    public PageView createPage(Connection connection, CreatePageRequest request) throws IOException, InterruptedException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("title", request.title());
        body.put("markdown", request.markdown());
        if (StringUtils.hasText(request.subtitle())) {
            body.put("subtitle", request.subtitle());
        }
        if (StringUtils.hasText(request.sourceName())) {
            body.put("source_name", request.sourceName());
        }
        if (StringUtils.hasText(request.imageStyle())) {
            body.put("image_style", request.imageStyle());
        }
        body.put("wait_seconds", 0);
        return pageView(send(connection, "POST", "/api/v1/pages", body, REQUEST_TIMEOUT));
    }

    /** Long-polls the page for up to {@code waitSeconds} until its cover and narration settle. */
    public PageView getPage(Connection connection, String pageId, int waitSeconds) throws IOException, InterruptedException {
        int wait = Math.max(0, Math.min(MAX_WAIT_SECONDS, waitSeconds));
        return pageView(send(connection, "GET", pagePath(pageId) + "?wait_seconds=" + wait, null,
                Duration.ofSeconds(wait).plus(WAIT_MARGIN)));
    }

    /** Starts new cover and/or narration jobs; the page URL stays the same. */
    public PageView regenerate(Connection connection, String pageId, boolean cover, boolean narration)
            throws IOException, InterruptedException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("cover", cover);
        body.put("narration", narration);
        return pageView(send(connection, "POST", pagePath(pageId) + "/regenerate", body, REQUEST_TIMEOUT));
    }

    public void deletePage(Connection connection, String pageId) throws IOException, InterruptedException {
        send(connection, "DELETE", pagePath(pageId), null, REQUEST_TIMEOUT);
    }

    /** Lists at most one page: checks the address, the key and that the API answers. */
    public void checkConnection(Connection connection) throws IOException, InterruptedException {
        JsonNode response = send(connection, "GET", "/api/v1/pages?limit=1", null, REQUEST_TIMEOUT);
        if (response == null || !response.path("pages").isArray()) {
            throw new ParrotBoxException(200, "invalid_response", "ParrotBox 返回的不是页面列表，请检查地址是否指向 ParrotBox。");
        }
    }

    private String pagePath(String pageId) throws ParrotBoxException {
        if (pageId == null || !PAGE_ID.matcher(pageId).matches()) {
            throw new ParrotBoxException(0, "invalid_page_id", "ParrotBox 分享页 ID 无效。");
        }
        return "/api/v1/pages/" + pageId;
    }

    private JsonNode send(Connection connection, String method, String path, Object body, Duration timeout)
            throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(connection.baseUrl() + path))
                .timeout(timeout)
                .header("Authorization", "Bearer " + connection.apiKey())
                .header("Accept", "application/json");
        if (body == null) {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            builder.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body), StandardCharsets.UTF_8));
        }
        HttpResponse<String> response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        int status = response.statusCode();
        if (status < 200 || status >= 300) {
            throw error(status, response.body());
        }
        if (status == 204 || !StringUtils.hasText(response.body())) {
            return null;
        }
        try {
            return objectMapper.readTree(response.body());
        } catch (JsonProcessingException exception) {
            throw new ParrotBoxException(status, "invalid_response", "ParrotBox 返回了无法解析的响应。");
        }
    }

    private ParrotBoxException error(int status, String body) {
        String code = "http_" + status;
        String message = null;
        if (StringUtils.hasText(body)) {
            try {
                JsonNode json = objectMapper.readTree(body);
                if (json.path("error").isTextual()) {
                    code = json.path("error").asText();
                }
                if (json.path("message").isTextual()) {
                    message = json.path("message").asText();
                }
            } catch (JsonProcessingException ignored) {
                // Not a ParrotBox JSON error (for example a proxy page); report the status only.
            }
        }
        String text = "ParrotBox 返回 HTTP " + status + (StringUtils.hasText(message) ? "：" + message.strip() : "");
        return new ParrotBoxException(status, code, text.length() <= MAX_ERROR_LENGTH ? text : text.substring(0, MAX_ERROR_LENGTH));
    }

    private PageView pageView(JsonNode json) throws ParrotBoxException {
        if (json == null || !json.isObject()) {
            throw new ParrotBoxException(200, "invalid_response", "ParrotBox 返回的分享页数据为空。");
        }
        String id = text(json, "id");
        if (id == null || !PAGE_ID.matcher(id).matches()) {
            throw new ParrotBoxException(200, "invalid_response", "ParrotBox 返回的分享页 ID 无效。");
        }
        return new PageView(
                id,
                httpUrl(text(json, "url")),
                text(json, "title"),
                lower(text(json, "status")),
                json.path("ready").asBoolean(false),
                asset(json.path("cover")),
                asset(json.path("narration"))
        );
    }

    private Asset asset(JsonNode json) {
        if (json == null || !json.isObject()) {
            return new Asset("SKIPPED", null, null, false);
        }
        String status = text(json, "status");
        String error = text(json, "error");
        if (error == null) {
            error = text(json, "reason");
        }
        return new Asset(
                status == null ? "SKIPPED" : status.toUpperCase(Locale.ROOT),
                httpUrl(text(json, "url")),
                error == null ? null : limit(error),
                json.path("truncated").asBoolean(false)
        );
    }

    private static String text(JsonNode json, String field) {
        JsonNode value = json.path(field);
        return value.isTextual() && StringUtils.hasText(value.asText()) ? value.asText().strip() : null;
    }

    private static String lower(String value) {
        return value == null ? null : value.toLowerCase(Locale.ROOT);
    }

    private static String limit(String value) {
        return value.length() <= MAX_ERROR_LENGTH ? value : value.substring(0, MAX_ERROR_LENGTH);
    }

    /** The value when it is an absolute http(s) URL, otherwise null. */
    static String httpUrl(String value) {
        if (value == null) {
            return null;
        }
        try {
            URI uri = URI.create(value);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            return (scheme.equals("http") || scheme.equals("https")) && StringUtils.hasText(uri.getHost()) ? value : null;
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    public record Connection(String baseUrl, String apiKey) {
        @Override
        public String toString() {
            return "Connection[baseUrl=" + baseUrl + "]";
        }
    }

    public record CreatePageRequest(String title, String markdown, String subtitle, String sourceName, String imageStyle) {
    }

    /** ParrotBox page view. {@code status} is the page lifecycle: active, revoked or expired. */
    public record PageView(String id, String url, String title, String status, boolean ready, Asset cover, Asset narration) {
        public boolean active() {
            return status == null || "active".equals(status);
        }
    }

    /** Cover or narration: {@code status} is SKIPPED, PENDING, GENERATING, READY or FAILED. */
    public record Asset(String status, String url, String error, boolean truncated) {
        public boolean ready() {
            return "READY".equals(status);
        }

        public boolean inProgress() {
            return "PENDING".equals(status) || "GENERATING".equals(status);
        }
    }

    /** A ParrotBox HTTP error or an unusable response. {@code statusCode} is 0 when no request was sent. */
    public static final class ParrotBoxException extends IOException {
        private final int statusCode;
        private final String errorCode;

        public ParrotBoxException(int statusCode, String errorCode, String message) {
            super(message);
            this.statusCode = statusCode;
            this.errorCode = errorCode;
        }

        public int statusCode() {
            return statusCode;
        }

        public String errorCode() {
            return errorCode;
        }

        /** Server errors, timeouts and rate limits may succeed later; other errors will not. */
        public boolean retryable() {
            return statusCode >= 500 || statusCode == 408 || statusCode == 429;
        }
    }
}
