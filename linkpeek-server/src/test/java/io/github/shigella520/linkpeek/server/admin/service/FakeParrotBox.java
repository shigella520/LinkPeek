package io.github.shigella520.linkpeek.server.admin.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * In-process stand-in for the ParrotBox page API ({@code /api/v1/pages}), following the contract of
 * ParrotBox's ApiController/PageJson: bearer auth, unknown create fields rejected, snake_case views
 * with cover/narration asset objects. Assets start pending and settle after {@link #pollsBeforeSettled}
 * GET requests to the configured outcomes.
 */
final class FakeParrotBox implements AutoCloseable {
    static final String API_KEY = "pb-test-key-0123456789";
    private static final Set<String> CREATE_FIELDS = Set.of("title", "markdown", "subtitle", "source_name",
            "source_url", "image_style", "cover", "narration", "expires_in_days", "wait_seconds");
    private static final ObjectMapper JSON = new ObjectMapper();

    private final HttpServer server;
    final List<Request> requests = new CopyOnWriteArrayList<>();
    final Map<String, Page> pages = new ConcurrentHashMap<>();
    private final AtomicInteger nextPage = new AtomicInteger(1);

    volatile int createStatus = 201;
    volatile int getStatus = 200;
    volatile int deleteStatus = 204;
    volatile int pollsBeforeSettled = 1;
    volatile String coverOutcome = "ready";
    volatile String coverError = "Image provider returned HTTP 500";
    volatile String narrationOutcome = "ready";
    volatile String narrationError = "TTS provider returned HTTP 500";
    /** When set, GET page requests wait for it before answering (keeps a publish operation in flight). */
    volatile CountDownLatch getGate;

    FakeParrotBox() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "fake-parrotbox");
            thread.setDaemon(true);
            return thread;
        }));
        server.createContext("/", this::handle);
        server.start();
    }

    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    void reset() {
        requests.clear();
        pages.clear();
        createStatus = 201;
        getStatus = 200;
        deleteStatus = 204;
        pollsBeforeSettled = 1;
        coverOutcome = "ready";
        narrationOutcome = "ready";
        CountDownLatch gate = getGate;
        getGate = null;
        if (gate != null) {
            gate.countDown();
        }
    }

    List<Request> requests(String method, String pathPrefix) {
        return requests.stream().filter(r -> r.method().equals(method) && r.path().startsWith(pathPrefix)).toList();
    }

    /** Adds an existing page whose assets are still generating. */
    Page addPage() {
        Page page = newPage("已有分享页");
        pages.put(page.id, page);
        return page;
    }

    @Override
    public void close() {
        reset();
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String path = exchange.getRequestURI().getPath();
        String query = exchange.getRequestURI().getRawQuery();
        String method = exchange.getRequestMethod();
        requests.add(new Request(method, path, query, exchange.getRequestHeaders().getFirst("Authorization"), body));
        try {
            if (!("Bearer " + API_KEY).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                error(exchange, 401, "unauthorized", "A valid API key is required (Authorization: Bearer <key>).");
                return;
            }
            if (path.equals("/api/v1/pages") && method.equals("GET")) {
                send(exchange, 200, Map.of("pages", List.of(), "total", 0));
            } else if (path.equals("/api/v1/pages") && method.equals("POST")) {
                create(exchange, body);
            } else if (path.startsWith("/api/v1/pages/")) {
                String rest = path.substring("/api/v1/pages/".length());
                boolean regenerate = rest.endsWith("/regenerate");
                Page page = pages.get(regenerate ? rest.substring(0, rest.length() - "/regenerate".length()) : rest);
                if (page == null) {
                    error(exchange, 404, "not_found", "Page was not found.");
                } else if (regenerate && method.equals("POST")) {
                    regenerate(exchange, page, body);
                } else if (method.equals("GET")) {
                    get(exchange, page);
                } else if (method.equals("DELETE")) {
                    if (deleteStatus >= 300) {
                        error(exchange, deleteStatus, "internal_error", "Unexpected server error.");
                    } else {
                        pages.remove(page.id);
                        exchange.sendResponseHeaders(204, -1);
                    }
                } else {
                    error(exchange, 405, "method_not_allowed", "Method not allowed.");
                }
            } else {
                error(exchange, 404, "not_found", "No route.");
            }
        } finally {
            exchange.close();
        }
    }

    private void create(HttpExchange exchange, String body) throws IOException {
        if (createStatus >= 300) {
            error(exchange, createStatus, "internal_error", "Unexpected server error.");
            return;
        }
        JsonNode json = JSON.readTree(body);
        List<String> unknown = new ArrayList<>();
        json.fieldNames().forEachRemaining(name -> {
            if (!CREATE_FIELDS.contains(name)) {
                unknown.add(name);
            }
        });
        if (!unknown.isEmpty()) {
            error(exchange, 400, "invalid_argument", "Unknown field(s): " + String.join(", ", unknown) + ".");
            return;
        }
        if (!json.path("title").isTextual() || !json.path("markdown").isTextual()) {
            error(exchange, 400, "invalid_argument", "title is required.");
            return;
        }
        Page page = newPage(json.path("title").asText());
        pages.put(page.id, page);
        send(exchange, 201, page.view(baseUrl()));
    }

    private void get(HttpExchange exchange, Page page) throws IOException {
        CountDownLatch gate = getGate;
        if (gate != null) {
            try {
                gate.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        }
        if (getStatus >= 300) {
            error(exchange, getStatus, "internal_error", "Unexpected server error.");
            return;
        }
        if (page.generating() && page.polls.incrementAndGet() >= pollsBeforeSettled) {
            page.settle(coverOutcome, coverError, narrationOutcome, narrationError);
        }
        if (page.generating()) {
            // Stand-in for the long poll, so a client that keeps polling does not spin.
            try {
                Thread.sleep(100);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        }
        send(exchange, 200, page.view(baseUrl()));
    }

    private void regenerate(HttpExchange exchange, Page page, String body) throws IOException {
        JsonNode json = body.isBlank() ? JSON.createObjectNode() : JSON.readTree(body);
        boolean cover = !json.path("cover").isBoolean() || json.path("cover").asBoolean();
        boolean narration = !json.path("narration").isBoolean() || json.path("narration").asBoolean();
        if (page.revoked) {
            error(exchange, 409, "conflict", "Revoked pages cannot be regenerated.");
            return;
        }
        page.polls.set(0);
        if (cover) {
            page.cover = "pending";
        }
        if (narration) {
            page.narration = "pending";
        }
        send(exchange, 200, page.view(baseUrl()));
    }

    private Page newPage(String title) {
        return new Page("page" + nextPage.getAndIncrement() + "-abcdefghijklmnop", title);
    }

    private static void error(HttpExchange exchange, int status, String code, String message) throws IOException {
        send(exchange, status, Map.of("error", code, "message", message));
    }

    private static void send(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(body);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    record Request(String method, String path, String query, String authorization, String body) {
        JsonNode json() throws IOException {
            return JSON.readTree(body);
        }
    }

    static final class Page {
        final String id;
        final String title;
        final AtomicInteger polls = new AtomicInteger();
        volatile String cover = "pending";
        volatile String narration = "pending";
        volatile String coverErrorText;
        volatile String narrationErrorText;
        volatile int coverVersion;
        volatile int narrationVersion;
        volatile boolean revoked;

        Page(String id, String title) {
            this.id = id;
            this.title = title;
        }

        boolean generating() {
            return cover.equals("pending") || narration.equals("pending");
        }

        void settle(String coverOutcome, String coverError, String narrationOutcome, String narrationError) {
            if (cover.equals("pending")) {
                cover = coverOutcome;
                coverErrorText = coverOutcome.equals("ready") ? null : coverError;
                if (coverOutcome.equals("ready")) {
                    coverVersion++;
                }
            }
            if (narration.equals("pending")) {
                narration = narrationOutcome;
                narrationErrorText = narrationOutcome.equals("ready") ? null : narrationError;
                if (narrationOutcome.equals("ready")) {
                    narrationVersion++;
                }
            }
        }

        Map<String, Object> view(String baseUrl) {
            Map<String, Object> json = new LinkedHashMap<>();
            json.put("id", id);
            json.put("url", baseUrl + "/p/" + id);
            json.put("title", title);
            json.put("status", revoked ? "revoked" : "active");
            json.put("ready", !generating());
            json.put("cover", asset(cover, coverVersion == 0 ? null : baseUrl + "/p/" + id + "/cover.png?v=" + coverVersion, coverErrorText));
            json.put("narration", asset(narration, narrationVersion == 0 ? null : baseUrl + "/p/" + id + "/audio.mp3?v=" + narrationVersion, narrationErrorText));
            json.put("created_at", "2026-11-30T00:00:00Z");
            json.put("expires_at", null);
            return json;
        }

        private static Map<String, Object> asset(String status, String url, String error) {
            Map<String, Object> json = new LinkedHashMap<>();
            json.put("status", status);
            if (url != null) {
                json.put("url", url);
            }
            if (error != null && !status.equals("ready") && !status.equals("pending")) {
                json.put(status.equals("skipped") ? "reason" : "error", error);
            }
            return json;
        }
    }
}
