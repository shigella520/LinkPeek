package io.github.shigella520.linkpeek.server.controller;

import io.github.shigella520.linkpeek.server.admin.model.ShareSummaryRunRecord;
import io.github.shigella520.linkpeek.server.admin.model.ShareSummaryTaskRecord;
import io.github.shigella520.linkpeek.server.admin.service.AdminAuthService;
import io.github.shigella520.linkpeek.server.admin.service.ParrotBoxConfigService;
import io.github.shigella520.linkpeek.server.admin.service.ShareSummaryPublishService;
import io.github.shigella520.linkpeek.server.admin.service.ShareSummaryService;
import io.github.shigella520.linkpeek.server.render.ShareSummaryMarkdownRenderer;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

@RestController
@RequestMapping("/api/admin/share-summary")
@Hidden
public class ShareSummaryAdminController {
    private final AdminAuthService adminAuthService;
    private final ShareSummaryService shareSummaryService;
    private final ShareSummaryPublishService publishService;
    private final ParrotBoxConfigService parrotBoxConfigService;

    public ShareSummaryAdminController(
            AdminAuthService adminAuthService,
            ShareSummaryService shareSummaryService,
            ShareSummaryPublishService publishService,
            ParrotBoxConfigService parrotBoxConfigService
    ) {
        this.adminAuthService = adminAuthService;
        this.shareSummaryService = shareSummaryService;
        this.publishService = publishService;
        this.parrotBoxConfigService = parrotBoxConfigService;
    }

    @GetMapping("/parrotbox-config")
    public ParrotBoxConfigService.ConfigResponse parrotBoxConfig(HttpServletRequest request) {
        adminAuthService.requireAuthenticated(request);
        return parrotBoxConfigService.config();
    }

    @PutMapping("/parrotbox-config")
    public ParrotBoxConfigService.ConfigResponse updateParrotBoxConfig(
            HttpServletRequest request,
            @RequestBody ParrotBoxConfigService.ConfigRequest configRequest
    ) {
        adminAuthService.requireAuthenticated(request);
        return handle(() -> parrotBoxConfigService.save(configRequest));
    }

    /** Tests the given (or, for blank fields, the saved) address and key without saving them. */
    @PostMapping("/parrotbox-config/test")
    public ParrotBoxConfigService.TestResponse testParrotBoxConfig(
            HttpServletRequest request,
            @RequestBody(required = false) ParrotBoxConfigService.ConfigRequest configRequest
    ) {
        adminAuthService.requireAuthenticated(request);
        return parrotBoxConfigService.test(configRequest);
    }

    @PostMapping("/runs/{runId}/publish")
    public ResponseEntity<ShareSummaryRunRecord> publish(HttpServletRequest request, @PathVariable long runId) {
        adminAuthService.requireAuthenticated(request);
        return ResponseEntity.accepted().body(handle(() -> publishService.publish(runId)));
    }

    @PostMapping("/runs/{runId}/cover/regenerate")
    public ResponseEntity<ShareSummaryRunRecord> regenerateCover(HttpServletRequest request, @PathVariable long runId) {
        adminAuthService.requireAuthenticated(request);
        return ResponseEntity.accepted().body(handle(() -> publishService.regenerateAssets(runId, true, false)));
    }

    @PostMapping("/runs/{runId}/narration/regenerate")
    public ResponseEntity<ShareSummaryRunRecord> regenerateNarration(HttpServletRequest request, @PathVariable long runId) {
        adminAuthService.requireAuthenticated(request);
        return ResponseEntity.accepted().body(handle(() -> publishService.regenerateAssets(runId, false, true)));
    }

    /** 整体重新生成: new report text for the same window, published as a new ParrotBox page. */
    @PostMapping("/runs/{runId}/regenerate")
    public ResponseEntity<ShareSummaryRunRecord> regenerate(HttpServletRequest request, @PathVariable long runId,
            @RequestHeader(value = "Idempotency-Key", required = false) String requestKey) {
        adminAuthService.requireAuthenticated(request);
        return ResponseEntity.accepted().body(handle(() -> publishService.regenerateAll(runId, requestKey)));
    }

    @GetMapping("/tasks")
    public List<ShareSummaryTaskRecord> tasks(HttpServletRequest request) {
        adminAuthService.requireAuthenticated(request);
        return shareSummaryService.tasks();
    }

    @PostMapping("/tasks")
    public ShareSummaryTaskRecord createTask(
            HttpServletRequest request,
            @RequestBody ShareSummaryService.TaskRequest taskRequest
    ) {
        adminAuthService.requireAuthenticated(request);
        try {
            return shareSummaryService.createTask(taskRequest);
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, exception.getMessage(), exception);
        }
    }

    @PutMapping("/tasks/{taskId}")
    public ShareSummaryTaskRecord updateTask(
            HttpServletRequest request,
            @PathVariable long taskId,
            @RequestBody ShareSummaryService.TaskRequest taskRequest
    ) {
        adminAuthService.requireAuthenticated(request);
        try {
            return shareSummaryService.updateTask(taskId, taskRequest);
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, exception.getMessage(), exception);
        }
    }

    @DeleteMapping("/tasks/{taskId}")
    public ShareSummaryService.DeleteResponse deleteTask(HttpServletRequest request, @PathVariable long taskId) {
        adminAuthService.requireAuthenticated(request);
        return shareSummaryService.deleteTask(taskId);
    }

    @PostMapping("/tasks/{taskId}/run")
    public ShareSummaryRunRecord runTask(
            HttpServletRequest request,
            @PathVariable long taskId,
            @RequestBody(required = false) String requestBody
    ) {
        adminAuthService.requireAuthenticated(request);
        if (StringUtils.hasText(requestBody)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Manual window overrides are not supported.");
        }
        try {
            return shareSummaryService.runTask(taskId);
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, exception.getMessage(), exception);
        }
    }

    @GetMapping("/runs")
    public ShareSummaryService.RunPage runs(
            HttpServletRequest request,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size,
            @RequestParam(required = false) Long taskId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String triggerType
    ) {
        adminAuthService.requireAuthenticated(request);
        try {
            return shareSummaryService.runs(page, size, taskId, status, triggerType);
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, exception.getMessage(), exception);
        }
    }

    @GetMapping("/runs/{runId}")
    public ShareSummaryRunRecord run(HttpServletRequest request, @PathVariable long runId) {
        adminAuthService.requireAuthenticated(request);
        try {
            ShareSummaryRunRecord run = shareSummaryService.run(runId);
            run.setReportHtml(ShareSummaryMarkdownRenderer.toHtml(run.getReport()));
            return run;
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, exception.getMessage(), exception);
        }
    }

    @DeleteMapping("/runs/{runId}")
    public ShareSummaryService.DeleteRunResponse deleteRun(HttpServletRequest request, @PathVariable long runId) {
        adminAuthService.requireAuthenticated(request);
        try {
            return publishService.deleteRun(runId);
        } catch (IllegalStateException exception) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, exception.getMessage(), exception);
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, exception.getMessage(), exception);
        }
    }

    /**
     * JSON error body with the message, so the admin UI can show why an action was rejected. Without this,
     * the cause of a ResponseStatusException would be rendered by the HTML preview error handler.
     */
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, Object>> error(ResponseStatusException exception) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", exception.getStatusCode().value());
        body.put("message", exception.getReason() == null ? "Request failed." : exception.getReason());
        return ResponseEntity.status(exception.getStatusCode()).contentType(MediaType.APPLICATION_JSON).body(body);
    }

    private <T> T handle(Supplier<T> action) {
        try {
            return action.get();
        } catch (ShareSummaryPublishService.ShareSummaryPublishException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, exception.getMessage(), exception);
        } catch (IllegalStateException exception) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, exception.getMessage(), exception);
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, exception.getMessage(), exception);
        }
    }
}
