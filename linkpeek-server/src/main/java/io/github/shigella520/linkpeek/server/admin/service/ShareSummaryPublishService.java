package io.github.shigella520.linkpeek.server.admin.service;

import io.github.shigella520.linkpeek.server.admin.model.ShareSummaryPageStatus;
import io.github.shigella520.linkpeek.server.admin.model.ShareSummaryRunRecord;
import io.github.shigella520.linkpeek.server.admin.model.ShareSummaryRunStatus;
import io.github.shigella520.linkpeek.server.admin.persistence.ShareSummaryMapper;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;

/**
 * Publishes share summary reports to ParrotBox, which renders the public page, cover and narration.
 *
 * <p>A publish operation creates a page (or asks ParrotBox to regenerate assets of the current one),
 * stores the page id/URL and asset statuses on the run, then long-polls the page until it is
 * {@code ready} or {@link #publishDeadline} has passed since the operation was requested. The outcome
 * is one of {@link ShareSummaryPageStatus} READY, PARTIAL or FAILED (see {@link #outcome}) and fires
 * exactly one notification: {@code SHARE_SUMMARY_PAGE_READY} when the cover is ready, otherwise
 * {@code SHARE_SUMMARY_PAGE_FAILED}.
 *
 * <p>Only one operation per run is in flight (publish, regenerate cover/narration, 整体重新生成 or
 * delete); others are rejected with {@link IllegalStateException}. Operations left PUBLISHING by a
 * restart are resumed on startup.
 *
 * <p>ParrotBox cannot change a page's title or Markdown, so 整体重新生成 rewrites the report and
 * creates a new page: the run then points to the new link and the old page is left on ParrotBox.
 */
@Service
public class ShareSummaryPublishService {
    static final Duration DEFAULT_POLL_WAIT = Duration.ofSeconds(150);
    static final Duration DEFAULT_PUBLISH_DEADLINE = Duration.ofMinutes(20);
    static final Duration DEFAULT_RETRY_DELAY = Duration.ofSeconds(5);
    private static final String SOURCE_NAME = "LinkPeek";
    private static final int MAX_ERROR_LENGTH = 500;
    private static final int MAX_REQUEST_KEY_LENGTH = 128;
    private static final Logger log = LoggerFactory.getLogger(ShareSummaryPublishService.class);

    private final ShareSummaryMapper mapper;
    private final ShareSummaryService summaries;
    private final ParrotBoxConfigService config;
    private final ParrotBoxClient client;
    private final NotificationEventPublisher notifications;
    private final ExecutorService executor;
    private final Clock clock;
    private final Duration pollWait;
    private final Duration publishDeadline;
    private final Duration retryDelay;
    private final Set<Long> busyRuns = ConcurrentHashMap.newKeySet();
    private volatile boolean stopping;

    @Autowired
    public ShareSummaryPublishService(
            ShareSummaryMapper mapper,
            ShareSummaryService summaries,
            ParrotBoxConfigService config,
            ParrotBoxClient client,
            NotificationEventPublisher notifications,
            @Qualifier("shareSummaryPublishExecutor") ExecutorService executor,
            Clock clock
    ) {
        this(mapper, summaries, config, client, notifications, executor, clock,
                DEFAULT_POLL_WAIT, DEFAULT_PUBLISH_DEADLINE, DEFAULT_RETRY_DELAY);
    }

    ShareSummaryPublishService(
            ShareSummaryMapper mapper,
            ShareSummaryService summaries,
            ParrotBoxConfigService config,
            ParrotBoxClient client,
            NotificationEventPublisher notifications,
            ExecutorService executor,
            Clock clock,
            Duration pollWait,
            Duration publishDeadline,
            Duration retryDelay
    ) {
        this.mapper = mapper;
        this.summaries = summaries;
        this.config = config;
        this.client = client;
        this.notifications = notifications;
        this.executor = executor;
        this.clock = clock;
        this.pollWait = pollWait;
        this.publishDeadline = publishDeadline;
        this.retryDelay = retryDelay;
    }

    /** Auto publish after a scheduled or manual run's text succeeded. */
    @EventListener
    public void onTextSucceeded(ShareSummaryTextSucceededEvent event) {
        ParrotBoxConfigService.Settings settings = config.settings();
        if (!settings.configured() || !settings.autoPublish()) {
            log.info("share_summary_page_auto_publish_skipped runId={} configured={} autoPublish={}",
                    event.runId(), settings.configured(), settings.autoPublish());
            return;
        }
        if (!claim(event.runId())) {
            log.info("share_summary_page_auto_publish_skipped_busy runId={}", event.runId());
            return;
        }
        ShareSummaryRunRecord run = mapper.selectRun(event.runId());
        if (run == null) {
            release(event.runId());
            return;
        }
        startNewPage(run);
    }

    /** Publishes a report that has no page yet or whose last publish failed. */
    public ShareSummaryRunRecord publish(long runId) {
        ShareSummaryRunRecord run = existingRun(runId);
        requirePublishableText(run);
        String pageStatus = pageStatus(run);
        if (!ShareSummaryPageStatus.NOT_PUBLISHED.name().equals(pageStatus) && !ShareSummaryPageStatus.FAILED.name().equals(pageStatus)) {
            throw new IllegalStateException("该报告已发布到 ParrotBox；如需更新文字请使用“整体重新生成”。");
        }
        requireConfigured();
        requireClaim(runId);
        startNewPage(existingRun(runId));
        return summaries.run(runId);
    }

    /** Regenerates the cover and/or narration of the current page; the link stays the same. */
    public ShareSummaryRunRecord regenerateAssets(long runId, boolean cover, boolean narration) {
        ShareSummaryRunRecord run = existingRun(runId);
        if (!StringUtils.hasText(run.getPageId())) {
            throw new IllegalArgumentException("该报告还没有 ParrotBox 分享页，请先发布。");
        }
        ParrotBoxConfigService.Settings settings = requireConfigured();
        requireClaim(runId);
        boolean submitted = false;
        try {
            ParrotBoxClient.PageView view;
            try {
                view = client.regenerate(settings.connection(), run.getPageId(), cover, narration);
            } catch (IOException exception) {
                log.warn("share_summary_page_regenerate_failed runId={} pageId={} cover={} narration={} errorType={} message={}",
                        runId, run.getPageId(), cover, narration, exception.getClass().getSimpleName(), exception.getMessage());
                throw new ShareSummaryPublishException(requestError("请求重新生成失败", exception), exception);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new ShareSummaryPublishException("请求重新生成被中断。", exception);
            }
            long requestedAt = now();
            apply(run, view);
            run.setPageStatus(ShareSummaryPageStatus.PUBLISHING.name());
            run.setPublishError(null);
            run.setPublishRequestedAt(requestedAt);
            run.setPublishSettledAt(null);
            mapper.updatePublishState(run);
            log.info("share_summary_page_regenerate_requested runId={} pageId={} cover={} narration={}",
                    runId, run.getPageId(), cover, narration);
            submitted = submit(runId, requestedAt, () -> pollUntilSettled(runId, requestedAt, view));
        } finally {
            if (!submitted) {
                release(runId);
            }
        }
        return summaries.run(runId);
    }

    /**
     * 整体重新生成: rewrites the report for the same window and publishes it as a new page. Repeating a
     * request with the same {@code requestKey} returns the current state without starting again.
     */
    public ShareSummaryRunRecord regenerateAll(long runId, String requestKey) {
        String key = requestKey(requestKey);
        ShareSummaryRunRecord run = existingRun(runId);
        if (key.equals(run.getRegenerationRequestKey())) {
            return summaries.run(runId);
        }
        if (ShareSummaryRunStatus.RUNNING.name().equals(run.getStatus())) {
            throw new IllegalStateException("分享总结正在生成，请等待完成。");
        }
        requireConfigured();
        requireClaim(runId);
        mapper.updateRegenerationState(runId, "RUNNING", null, key);
        log.info("share_summary_regeneration_requested runId={} previousPageId={}", runId, run.getPageId());
        boolean submitted;
        try {
            executor.execute(() -> rewriteAndPublish(runId, key));
            submitted = true;
        } catch (RejectedExecutionException exception) {
            submitted = false;
        }
        if (!submitted) {
            mapper.updateRegenerationState(runId, "FAILED", "发布队列已满，请稍后重试。", key);
            release(runId);
            log.warn("share_summary_publish_rejected runId={} operation=regenerate", runId);
        }
        return summaries.run(runId);
    }

    /** Deletes the run and, best effort, its current ParrotBox page. Older pages replaced by 整体重新生成 stay. */
    public ShareSummaryService.DeleteRunResponse deleteRun(long runId) {
        if (!claim(runId)) {
            throw new IllegalStateException("分享页正在发布或生成，请完成后再删除。");
        }
        try {
            ShareSummaryRunRecord run = summaries.requireDeletableRun(runId);
            boolean pageDeleted = false;
            if (StringUtils.hasText(run.getPageId())) {
                ParrotBoxConfigService.Settings settings = config.settings();
                if (!settings.configured()) {
                    log.warn("share_summary_page_delete_skipped_not_configured runId={} pageId={}", runId, run.getPageId());
                } else {
                    try {
                        client.deletePage(settings.connection(), run.getPageId());
                        pageDeleted = true;
                        log.info("share_summary_page_deleted runId={} pageId={}", runId, run.getPageId());
                    } catch (IOException exception) {
                        log.warn("share_summary_page_delete_failed runId={} pageId={} errorType={} message={}",
                                runId, run.getPageId(), exception.getClass().getSimpleName(), exception.getMessage());
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                        log.warn("share_summary_page_delete_failed runId={} pageId={} errorType=InterruptedException", runId, run.getPageId());
                    }
                }
            }
            ShareSummaryService.DeleteRunResponse deleted = summaries.deleteRun(runId);
            return new ShareSummaryService.DeleteRunResponse(deleted.deleted(), pageDeleted);
        } finally {
            release(runId);
        }
    }

    /** Resumes operations interrupted by a restart: polls pages left PUBLISHING, fails unfinished rewrites. */
    @EventListener(ApplicationReadyEvent.class)
    public void resumeInterrupted() {
        int failedRewrites = mapper.failInterruptedRegenerations("服务重启，整体重新生成已中断，请重新提交。");
        int resumed = 0;
        for (ShareSummaryRunRecord run : mapper.selectRunsByPageStatus(ShareSummaryPageStatus.PUBLISHING.name())) {
            long runId = run.getId();
            if (!claim(runId)) {
                continue;
            }
            long requestedAt = run.getPublishRequestedAt() == null ? now() : run.getPublishRequestedAt();
            if (run.getPublishRequestedAt() == null) {
                run.setPublishRequestedAt(requestedAt);
                mapper.updatePublishState(run);
            }
            if (!StringUtils.hasText(run.getPageId())) {
                // The create request may or may not have reached ParrotBox; the id was never stored.
                settleFailed(run, requestedAt, "PublishInterrupted", "服务重启时分享页尚未创建完成，请重新发布。");
                release(runId);
                continue;
            }
            if (submit(runId, requestedAt, () -> pollUntilSettled(runId, requestedAt, null))) {
                resumed++;
            }
        }
        if (resumed > 0 || failedRewrites > 0) {
            log.info("share_summary_publish_resumed polling={} interruptedRegenerations={}", resumed, failedRewrites);
        }
    }

    @PreDestroy
    public void stop() {
        stopping = true;
    }

    boolean busy(long runId) {
        return busyRuns.contains(runId);
    }

    /** Marks the run PUBLISHING for a new page and queues create + poll. The caller holds the claim. */
    private void startNewPage(ShareSummaryRunRecord run) {
        long runId = run.getId();
        long requestedAt = now();
        clearPage(run);
        run.setPageStatus(ShareSummaryPageStatus.PUBLISHING.name());
        run.setPublishRequestedAt(requestedAt);
        mapper.updatePublishState(run);
        log.info("share_summary_page_publish_queued runId={}", runId);
        submit(runId, requestedAt, () -> createAndPoll(runId, requestedAt));
    }

    private void rewriteAndPublish(long runId, String key) {
        try {
            ShareSummaryRunRecord rewritten;
            try {
                rewritten = summaries.rewriteReport(runId);
            } catch (RuntimeException exception) {
                String error = ShareSummaryAssetErrors.errorMessage(exception, null, "整体重新生成失败。");
                mapper.updateRegenerationState(runId, "FAILED", error, key);
                log.warn("share_summary_regeneration_failed runId={} errorType={}", runId, exception.getClass().getSimpleName());
                return;
            }
            // The text step succeeded; the new page's progress is tracked by page_status from here on.
            mapper.updateRegenerationState(runId, "SUCCESS", null, key);
            String previousPageId = rewritten.getPageId();
            long requestedAt = now();
            clearPage(rewritten);
            rewritten.setPageStatus(ShareSummaryPageStatus.PUBLISHING.name());
            rewritten.setPublishRequestedAt(requestedAt);
            mapper.updatePublishState(rewritten);
            log.info("share_summary_page_replacing runId={} previousPageId={}", runId, previousPageId);
            guarded(runId, requestedAt, () -> createAndPoll(runId, requestedAt));
        } catch (RuntimeException exception) {
            log.warn("share_summary_regeneration_failed runId={} errorType={} message={}",
                    runId, exception.getClass().getSimpleName(), exception.getMessage(), exception);
        } finally {
            release(runId);
        }
    }

    private void createAndPoll(long runId, long requestedAt) {
        ShareSummaryRunRecord run = mapper.selectRun(runId);
        if (run == null) {
            return;
        }
        ParrotBoxConfigService.Settings settings = config.settings();
        if (!settings.configured()) {
            settleFailed(run, requestedAt, "NotConfigured", "ParrotBox 未配置，无法发布。");
            return;
        }
        ParrotBoxClient.PageView view;
        try {
            view = client.createPage(settings.connection(), new ParrotBoxClient.CreatePageRequest(
                    summaries.shareTitle(run),
                    run.getReport(),
                    summaries.shareSubtitle(run),
                    SOURCE_NAME,
                    settings.imageStyle()
            ));
        } catch (IOException exception) {
            log.warn("share_summary_page_create_failed runId={} errorType={} message={}",
                    runId, exception.getClass().getSimpleName(), exception.getMessage());
            settleFailed(run, requestedAt, errorType(exception), requestError("创建分享页失败", exception));
            return;
        } catch (InterruptedException exception) {
            // Shutting down: the page may exist without its id; startup recovery marks the run FAILED.
            Thread.currentThread().interrupt();
            return;
        }
        apply(run, view);
        mapper.updatePublishState(run);
        log.info("share_summary_page_created runId={} pageId={} coverStatus={} narrationStatus={}",
                runId, view.id(), view.cover().status(), view.narration().status());
        pollUntilSettled(runId, requestedAt, view);
    }

    /** Long-polls the run's page until it settles or the operation's deadline passes. */
    private void pollUntilSettled(long runId, long requestedAt, ParrotBoxClient.PageView initial) {
        ParrotBoxClient.PageView view = initial;
        long deadline = requestedAt + publishDeadline.toMillis();
        while (!stopping) {
            ShareSummaryRunRecord run = mapper.selectRun(runId);
            if (run == null || !ShareSummaryPageStatus.PUBLISHING.name().equals(run.getPageStatus())
                    || run.getPublishRequestedAt() == null || run.getPublishRequestedAt() != requestedAt) {
                return;
            }
            if (view != null && (view.ready() || !view.active())) {
                settle(run, requestedAt, view, false);
                return;
            }
            long remainingMillis = deadline - now();
            if (remainingMillis <= 0) {
                settle(run, requestedAt, view, true);
                return;
            }
            ParrotBoxConfigService.Settings settings = config.settings();
            if (!settings.configured()) {
                settleFailed(run, requestedAt, "NotConfigured", "ParrotBox 配置已清除，无法继续获取分享页状态。");
                return;
            }
            int waitSeconds = (int) Math.max(1, Math.min(pollWait.toSeconds(), (remainingMillis + 999) / 1000));
            try {
                view = client.getPage(settings.connection(), run.getPageId(), waitSeconds);
                apply(run, view);
                mapper.updatePublishState(run);
            } catch (ParrotBoxClient.ParrotBoxException exception) {
                if (!exception.retryable()) {
                    log.warn("share_summary_page_poll_failed runId={} pageId={} status={} retryable=false",
                            runId, run.getPageId(), exception.statusCode());
                    settleFailed(run, requestedAt, errorType(exception), exception.statusCode() == 404
                            ? "分享页在 ParrotBox 上不存在（可能已被删除）。"
                            : requestError("获取分享页状态失败", exception));
                    return;
                }
                log.warn("share_summary_page_poll_failed runId={} pageId={} status={} retryable=true",
                        runId, run.getPageId(), exception.statusCode());
                if (!pause(deadline)) {
                    return;
                }
            } catch (IOException exception) {
                log.warn("share_summary_page_poll_failed runId={} pageId={} errorType={} retryable=true",
                        runId, run.getPageId(), exception.getClass().getSimpleName());
                if (!pause(deadline)) {
                    return;
                }
            } catch (InterruptedException exception) {
                // Shutting down: the run stays PUBLISHING and polling resumes on the next start.
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private boolean pause(long deadline) {
        long sleepMillis = Math.min(retryDelay.toMillis(), Math.max(0, deadline - now()));
        try {
            Thread.sleep(Math.max(1, sleepMillis));
            return !stopping;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private void settle(ShareSummaryRunRecord run, long requestedAt, ParrotBoxClient.PageView view, boolean timedOut) {
        if (view == null) {
            settleFailed(run, requestedAt, "PublishTimeout", "等待 ParrotBox 生成分享页超时。");
            return;
        }
        apply(run, view);
        Outcome outcome = outcome(view, timedOut);
        run.setPageStatus(outcome.status().name());
        run.setPublishError(outcome.errorMessage());
        finish(run, requestedAt, outcome.errorType(), outcome.errorMessage());
    }

    private void settleFailed(ShareSummaryRunRecord run, long requestedAt, String errorType, String errorMessage) {
        run.setPageStatus(ShareSummaryPageStatus.FAILED.name());
        run.setPublishError(limit(errorMessage));
        finish(run, requestedAt, errorType, run.getPublishError());
    }

    private void finish(ShareSummaryRunRecord run, long requestedAt, String errorType, String errorMessage) {
        run.setPublishSettledAt(now());
        if (mapper.settlePublishState(run, requestedAt) != 1) {
            return;
        }
        log.info("share_summary_page_settled runId={} pageId={} pageStatus={} coverStatus={} narrationStatus={}",
                run.getId(), run.getPageId(), run.getPageStatus(), run.getCoverStatus(), run.getNarrationStatus());
        ShareSummaryRunRecord settled = mapper.selectRun(run.getId());
        if (settled == null) {
            return;
        }
        settled.setShareTitle(summaries.shareTitle(settled));
        try {
            boolean coverReady = "READY".equals(settled.getCoverStatus());
            boolean usable = ShareSummaryPageStatus.READY.name().equals(settled.getPageStatus())
                    || ShareSummaryPageStatus.PARTIAL.name().equals(settled.getPageStatus());
            if (usable && coverReady) {
                notifications.publishShareSummaryPageReady(settled, errorType, errorMessage);
            } else {
                notifications.publishShareSummaryPageFailed(settled, errorType, errorMessage);
            }
        } catch (RuntimeException exception) {
            log.warn("share_summary_page_notification_failed runId={} message={}", run.getId(), exception.getMessage(), exception);
        }
    }

    /**
     * Final status of a page that is ready (or whose operation timed out):
     * <ul>
     *     <li>revoked or expired on ParrotBox: FAILED;</li>
     *     <li>cover READY and narration READY or SKIPPED: READY;</li>
     *     <li>otherwise PARTIAL when a cover (also an older one kept after a failed regeneration) or the
     *     narration is available, and FAILED when neither is.</li>
     * </ul>
     * Assets still pending when the deadline passed count as failed ("超时").
     */
    static Outcome outcome(ParrotBoxClient.PageView view, boolean timedOut) {
        if (!view.active()) {
            return new Outcome(ShareSummaryPageStatus.FAILED, "revoked".equals(view.status()) ? "PageRevoked" : "PageExpired",
                    "revoked".equals(view.status()) ? "分享页已在 ParrotBox 撤销。" : "分享页已在 ParrotBox 过期。");
        }
        ParrotBoxClient.Asset cover = view.cover();
        ParrotBoxClient.Asset narration = view.narration();
        List<String> problems = new ArrayList<>();
        String errorType = null;
        if (!cover.ready()) {
            problems.add(assetProblem("封面", cover));
            errorType = cover.inProgress() ? "PublishTimeout" : "SKIPPED".equals(cover.status()) ? "CoverSkipped" : "CoverFailed";
        }
        boolean narrationOk = narration.ready() || "SKIPPED".equals(narration.status());
        if (!narrationOk) {
            problems.add(assetProblem("朗读", narration));
            if (errorType == null) {
                errorType = narration.inProgress() ? "PublishTimeout" : "NarrationFailed";
            }
        }
        if (cover.ready() && narrationOk) {
            return new Outcome(ShareSummaryPageStatus.READY, null, null);
        }
        String message = limit(String.join("；", problems));
        if (timedOut && (cover.inProgress() || narration.inProgress())) {
            message = limit("等待 ParrotBox 生成超时：" + message);
        }
        boolean usable = cover.ready() || cover.url() != null || narration.url() != null;
        return new Outcome(usable ? ShareSummaryPageStatus.PARTIAL : ShareSummaryPageStatus.FAILED, errorType, message);
    }

    private static String assetProblem(String label, ParrotBoxClient.Asset asset) {
        if (asset.inProgress()) {
            return label + "生成超时";
        }
        if ("SKIPPED".equals(asset.status())) {
            return label + "未生成" + (StringUtils.hasText(asset.error()) ? "：" + asset.error() : "");
        }
        return label + "生成失败" + (StringUtils.hasText(asset.error()) ? "：" + asset.error() : "");
    }

    private void apply(ShareSummaryRunRecord run, ParrotBoxClient.PageView view) {
        run.setPageId(view.id());
        if (view.url() != null) {
            run.setPageUrl(view.url());
        }
        run.setCoverStatus(view.cover().status());
        run.setCoverUrl(view.cover().url());
        run.setNarrationStatus(view.narration().status());
        run.setNarrationUrl(view.narration().url());
    }

    private static void clearPage(ShareSummaryRunRecord run) {
        run.setPageId(null);
        run.setPageUrl(null);
        run.setCoverStatus(null);
        run.setCoverUrl(null);
        run.setNarrationStatus(null);
        run.setNarrationUrl(null);
        run.setPublishError(null);
        run.setPublishSettledAt(null);
    }

    /**
     * Queues {@code job} for the claimed run; the claim is released when the job ends. On rejection the
     * operation fails and the claim is released immediately.
     */
    private boolean submit(long runId, long requestedAt, Runnable job) {
        try {
            executor.execute(() -> {
                try {
                    guarded(runId, requestedAt, job);
                } finally {
                    release(runId);
                }
            });
            return true;
        } catch (RejectedExecutionException exception) {
            log.warn("share_summary_publish_rejected runId={}", runId);
            ShareSummaryRunRecord run = mapper.selectRun(runId);
            if (run != null) {
                settleFailed(run, requestedAt, "RejectedExecutionException", "发布队列已满，请稍后重试。");
            }
            release(runId);
            return false;
        }
    }

    /** Runs {@code job}; an unexpected error fails the operation instead of leaving it PUBLISHING. */
    private void guarded(long runId, long requestedAt, Runnable job) {
        try {
            job.run();
        } catch (RuntimeException exception) {
            log.warn("share_summary_publish_job_failed runId={} errorType={} message={}",
                    runId, exception.getClass().getSimpleName(), exception.getMessage(), exception);
            try {
                ShareSummaryRunRecord run = mapper.selectRun(runId);
                if (run != null) {
                    settleFailed(run, requestedAt, exception.getClass().getSimpleName(),
                            ShareSummaryAssetErrors.errorMessage(exception, null, "发布分享页时出错。"));
                }
            } catch (RuntimeException settleException) {
                log.warn("share_summary_publish_failure_save_failed runId={} message={}", runId, settleException.getMessage());
            }
        }
    }

    private boolean claim(long runId) {
        return busyRuns.add(runId);
    }

    private void requireClaim(long runId) {
        if (!claim(runId)) {
            throw new IllegalStateException("分享页正在发布或生成，请稍后再试。");
        }
    }

    private void release(long runId) {
        busyRuns.remove(runId);
    }

    private ShareSummaryRunRecord existingRun(long runId) {
        ShareSummaryRunRecord run = mapper.selectRun(runId);
        if (run == null) {
            throw new IllegalArgumentException("Share summary run was not found.");
        }
        return run;
    }

    private static void requirePublishableText(ShareSummaryRunRecord run) {
        if (!ShareSummaryRunStatus.SUCCESS.name().equals(run.getStatus()) || !StringUtils.hasText(run.getReport())) {
            throw new IllegalArgumentException("只有文字生成成功的报告才能发布到 ParrotBox。");
        }
    }

    private ParrotBoxConfigService.Settings requireConfigured() {
        ParrotBoxConfigService.Settings settings = config.settings();
        if (!settings.configured()) {
            throw new IllegalArgumentException("请先在“ParrotBox 配置”中填写地址和 API Key。");
        }
        return settings;
    }

    private static String pageStatus(ShareSummaryRunRecord run) {
        return StringUtils.hasText(run.getPageStatus()) ? run.getPageStatus() : ShareSummaryPageStatus.NOT_PUBLISHED.name();
    }

    private static String requestKey(String key) {
        if (!StringUtils.hasText(key)) {
            return UUID.randomUUID().toString();
        }
        String stripped = key.strip();
        if (stripped.length() > MAX_REQUEST_KEY_LENGTH) {
            throw new IllegalArgumentException("请求标识过长。");
        }
        return stripped;
    }

    private static String errorType(IOException exception) {
        if (exception instanceof ParrotBoxClient.ParrotBoxException parrotBoxException && parrotBoxException.statusCode() > 0) {
            return "ParrotBoxHttpError";
        }
        return exception.getClass().getSimpleName();
    }

    private static String requestError(String prefix, IOException exception) {
        String detail = exception instanceof ParrotBoxClient.ParrotBoxException
                ? exception.getMessage()
                : ParrotBoxConfigService.connectionError(exception);
        return limit(prefix + "：" + detail);
    }

    private static String limit(String value) {
        if (value == null) {
            return null;
        }
        String stripped = value.strip();
        return stripped.length() <= MAX_ERROR_LENGTH ? stripped : stripped.substring(0, MAX_ERROR_LENGTH);
    }

    private long now() {
        return clock.millis();
    }

    record Outcome(ShareSummaryPageStatus status, String errorType, String errorMessage) {
    }

    /** ParrotBox could not be reached or rejected a synchronous request. */
    public static final class ShareSummaryPublishException extends RuntimeException {
        public ShareSummaryPublishException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
