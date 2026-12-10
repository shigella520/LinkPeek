package io.github.shigella520.linkpeek.server.web;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.shigella520.linkpeek.server.config.LinkPeekProperties;
import io.github.shigella520.linkpeek.server.service.LinkContentService;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Read-only MCP over Streamable HTTP, stateless: every POST carries one JSON-RPC message (or a batch) and gets
 * a JSON reply. No server-initiated messages, so GET (SSE) is not offered. Disabled unless
 * {@code linkpeek.mcp.token} is set.
 */
@RestController
public class McpController {
    private static final Logger log = LoggerFactory.getLogger(McpController.class);
    static final List<String> PROTOCOL_VERSIONS = List.of("2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05");
    /** Keep equal to bubblepilot-plugin/plugin.json; McpControllerTest checks it. */
    static final String SERVER_VERSION = "0.1.0";
    /**
     * The public domain reaches LinkPeek through Cloudflare, Nginx Proxy Manager and frp, and every hop on
     * that path adds at least one of these headers. BubblePilot calls /mcp directly over the LAN without
     * them, so a request carrying any of them came from the internet and is answered as if /mcp did not
     * exist, before the token is even looked at. This relies on the headers reaching the controller, so
     * {@code server.forward-headers-strategy} must stay unset: its filter or Tomcat valve may remove them.
     */
    private static final List<String> FORWARDING_HEADERS = List.of("X-Forwarded-For", "X-Real-IP", "Forwarded");
    private static final Set<String> READ_ARGUMENTS = Set.of("url", "maxChars");

    private final LinkContentService linkContentService;
    private final ObjectMapper mapper;
    private final byte[] tokenDigest;

    public McpController(LinkContentService linkContentService, LinkPeekProperties properties, ObjectMapper mapper) {
        this.linkContentService = linkContentService;
        this.mapper = mapper;
        String token = properties.getMcp().getToken();
        this.tokenDigest = token == null || token.isBlank() ? null : sha256(token.strip());
    }

    @GetMapping("/mcp")
    public ResponseEntity<Void> stream(HttpServletRequest request) {
        requireReachable(request);
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).header(HttpHeaders.ALLOW, "POST").build();
    }

    @DeleteMapping("/mcp")
    public ResponseEntity<Void> terminate(HttpServletRequest request) {
        requireReachable(request);
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).header(HttpHeaders.ALLOW, "POST").build();
    }

    @PostMapping(value = "/mcp", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Object> post(@RequestBody(required = false) String body, HttpServletRequest request) {
        requireReachable(request);
        if (request.getHeader(HttpHeaders.ORIGIN) != null) {
            log.info("mcp_request_rejected reason=origin status=403");
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(error(null, -32002, "Browser requests are not accepted."));
        }
        if (!authorized(request)) {
            log.info("mcp_request_rejected reason=unauthorized status=401");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .header(HttpHeaders.WWW_AUTHENTICATE, "Bearer realm=\"linkpeek\"")
                    .body(error(null, -32001, "A valid token is required (Authorization: Bearer <token>)."));
        }
        JsonNode message;
        try {
            message = mapper.readTree(body == null ? "" : body);
        } catch (JsonProcessingException exception) {
            message = null;
        }
        if (message == null || message.isMissingNode() || !(message.isObject() || message.isArray())) {
            return ResponseEntity.badRequest().body(error(null, -32700, "Parse error."));
        }
        if (message.isArray()) {
            List<Object> replies = new ArrayList<>();
            for (JsonNode item : message) {
                Object reply = handle(item);
                if (reply != null) {
                    replies.add(reply);
                }
            }
            return replies.isEmpty() ? ResponseEntity.accepted().build() : ResponseEntity.ok(replies);
        }
        Object reply = handle(message);
        return reply == null ? ResponseEntity.accepted().build() : ResponseEntity.ok(reply);
    }

    /** 404 when the endpoint is disabled or the request came through the public reverse proxy chain. */
    private void requireReachable(HttpServletRequest request) {
        if (tokenDigest == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        for (String header : FORWARDING_HEADERS) {
            if (request.getHeader(header) != null) {
                log.debug("mcp_request_rejected reason=forwarded status=404");
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            }
        }
    }

    private boolean authorized(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return false;
        }
        String token = header.substring(7).strip();
        // Comparing fixed-length digests keeps the comparison constant-time regardless of the token length.
        return !token.isEmpty() && MessageDigest.isEqual(sha256(token), tokenDigest);
    }

    /** Returns the JSON-RPC response, or null for notifications and client responses. */
    private Object handle(JsonNode message) {
        if (!message.isObject()) {
            return error(null, -32600, "Invalid request.");
        }
        JsonNode id = message.get("id");
        String method = message.path("method").asText(null);
        if (method == null) {
            // A response to a server request; this server never sends any.
            return null;
        }
        if (id == null || id.isNull()) {
            return null;
        }
        JsonNode params = message.path("params");
        try {
            return switch (method) {
                case "initialize" -> result(id, initialize(params));
                case "ping" -> result(id, Map.of());
                case "tools/list" -> result(id, Map.of("tools", McpTools.definitions()));
                case "tools/call" -> result(id, callTool(params));
                default -> error(id, -32601, "Method not found: " + method);
            };
        } catch (InvalidParams exception) {
            return error(id, -32602, exception.getMessage());
        }
    }

    private Map<String, Object> initialize(JsonNode params) {
        String requested = params.path("protocolVersion").asText("");
        String version = PROTOCOL_VERSIONS.contains(requested) ? requested : PROTOCOL_VERSIONS.get(1);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("protocolVersion", version);
        result.put("capabilities", Map.of("tools", Map.of("listChanged", false)));
        result.put("serverInfo", Map.of("name", "linkpeek", "title", "LinkPeek", "version", SERVER_VERSION));
        result.put("instructions", McpTools.INSTRUCTIONS);
        return result;
    }

    private Map<String, Object> callTool(JsonNode params) {
        String name = params.path("name").asText("");
        JsonNode args = params.path("arguments");
        if (!args.isMissingNode() && !args.isNull() && !args.isObject()) {
            throw new InvalidParams("arguments must be an object.");
        }
        if (!McpTools.READ_LINK_CONTENT.equals(name)) {
            throw new InvalidParams("Unknown tool: " + name);
        }
        return readLinkContent(args.isObject() ? args : mapper.createObjectNode());
    }

    private Map<String, Object> readLinkContent(JsonNode args) {
        long startedAt = System.nanoTime();
        String url;
        int maxChars;
        try {
            for (Iterator<String> names = args.fieldNames(); names.hasNext(); ) {
                String field = names.next();
                if (!READ_ARGUMENTS.contains(field)) {
                    throw new IllegalArgumentException("Unknown argument: " + field + ".");
                }
            }
            url = urlArgument(args.get("url"));
            maxChars = maxCharsArgument(args.get("maxChars"));
        } catch (IllegalArgumentException exception) {
            return toolError("INVALID_ARGUMENT", exception.getMessage(), "Fix the arguments to match the input schema.");
        }

        try {
            LinkContentService.LinkContent content = linkContentService.read(url, maxChars);
            log.info(
                    "mcp_tool_called tool={} previewKey={} provider={} cacheHit={} truncated={} durationMs={} status=ok",
                    McpTools.READ_LINK_CONTENT,
                    content.previewKey(),
                    content.provider(),
                    content.cacheHit(),
                    content.truncated(),
                    elapsedMillis(startedAt)
            );
            Map<String, Object> structured = new LinkedHashMap<>();
            structured.put("status", "ok");
            structured.put("provider", content.provider());
            structured.put("siteName", content.siteName());
            structured.put("canonicalUrl", content.canonicalUrl());
            structured.put("title", content.title());
            structured.put("description", content.description());
            structured.put("rawContent", content.rawContent());
            structured.put("truncated", content.truncated());
            structured.put("cacheHit", content.cacheHit());
            return toolResult(structured, false);
        } catch (LinkContentService.LinkContentException exception) {
            log.info(
                    "mcp_tool_called tool={} previewKey={} provider={} durationMs={} status=error code={}",
                    McpTools.READ_LINK_CONTENT,
                    exception.previewKey() == null ? "n/a" : exception.previewKey(),
                    exception.providerId() == null ? "n/a" : exception.providerId(),
                    elapsedMillis(startedAt),
                    exception.code()
            );
            return contentError(exception.code());
        } catch (RuntimeException exception) {
            log.error("mcp_tool_failed tool={} durationMs={}", McpTools.READ_LINK_CONTENT, elapsedMillis(startedAt), exception);
            return contentError(LinkContentService.ErrorCode.UPSTREAM_FETCH_FAILED);
        }
    }

    private static String urlArgument(JsonNode node) {
        if (node == null || node.isNull()) {
            throw new IllegalArgumentException("url is required.");
        }
        if (!node.isTextual()) {
            throw new IllegalArgumentException("url must be a string.");
        }
        String url = node.asText();
        if (url.isBlank() || url.length() > McpTools.MAX_URL_LENGTH) {
            throw new IllegalArgumentException("url must be 1 to " + McpTools.MAX_URL_LENGTH + " characters.");
        }
        return url;
    }

    private static int maxCharsArgument(JsonNode node) {
        if (node == null || node.isNull()) {
            return LinkContentService.DEFAULT_MAX_CHARS;
        }
        String range = LinkContentService.MIN_MAX_CHARS + " to " + LinkContentService.MAX_MAX_CHARS;
        if (!node.isNumber()) {
            throw new IllegalArgumentException("maxChars must be an integer from " + range + ".");
        }
        BigDecimal value = node.decimalValue();
        if (value.stripTrailingZeros().scale() > 0
                || value.compareTo(BigDecimal.valueOf(LinkContentService.MIN_MAX_CHARS)) < 0
                || value.compareTo(BigDecimal.valueOf(LinkContentService.MAX_MAX_CHARS)) > 0) {
            throw new IllegalArgumentException("maxChars must be an integer from " + range + ".");
        }
        return value.intValueExact();
    }

    private Map<String, Object> contentError(LinkContentService.ErrorCode code) {
        return switch (code) {
            case INVALID_URL -> toolError(code.name(),
                    "The url is not a valid http(s) URL.",
                    "Pass the full original link or the LinkPeek share link exactly as the user sent it.");
            case UNSUPPORTED_URL -> toolError(code.name(),
                    "LinkPeek cannot read this site or this kind of page.",
                    "Fall back to a generic web scraper (for example firecrawl_scrape) if one is available.");
            case RATE_LIMITED -> toolError(code.name(),
                    "Too many uncached reads in the last minute.",
                    "Do not retry now. Tell the user the post cannot be read at the moment and to try again later.");
            case UPSTREAM_FETCH_FAILED -> toolError(code.name(),
                    "The source site could not be read right now.",
                    "Do not retry blindly. Tell the user the post could not be read.");
        };
    }

    private Map<String, Object> toolError(String code, String message, String guidance) {
        Map<String, Object> structured = new LinkedHashMap<>();
        structured.put("status", "error");
        structured.put("code", code);
        structured.put("message", message);
        structured.put("guidance", guidance);
        return toolResult(structured, true);
    }

    private Map<String, Object> toolResult(Map<String, Object> structured, boolean isError) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("content", List.of(Map.of("type", "text", "text", text(structured))));
        result.put("structuredContent", structured);
        result.put("isError", isError);
        return result;
    }

    private String text(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private Map<String, Object> result(JsonNode id, Object result) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("jsonrpc", "2.0");
        response.put("id", id);
        response.put("result", result);
        return response;
    }

    private Map<String, Object> error(JsonNode id, int code, String message) {
        ObjectNode error = mapper.createObjectNode();
        error.put("code", code);
        error.put("message", message);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("jsonrpc", "2.0");
        response.put("id", id);
        response.put("error", error);
        return response;
    }

    private static long elapsedMillis(long startedAt) {
        return (System.nanoTime() - startedAt) / 1_000_000;
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is not available", exception);
        }
    }

    private static final class InvalidParams extends RuntimeException {
        InvalidParams(String message) {
            super(message);
        }
    }
}
