// Share summary report detail modal: report preview, ParrotBox share page and stage timings.
import {escapeAttribute, escapeHtml, formatDuration, formatTimestamp, formatTokenUsage, formatWindow} from "../../core/format.js";
import {fetchJson} from "../../core/api.js";
import {state} from "../../core/state.js";
import {closeModal, openModal, setFeedback} from "../../core/ui.js";
import {
    assetStatusLabel,
    copyShareSummaryUrl,
    openShareSummaryUrl,
    publishShareSummary,
    regenerateShareSummary,
    regenerateShareSummaryAsset,
    renderPageStatus,
    renderRegenerationButton,
    renderRunStatus,
    renderShareLinkButtons,
    renderShareSummaryPageActionButtons,
    scheduleShareSummaryRefresh,
    shareSummaryBusy,
} from "./runs.js";

export function bindShareSummaryAssetButtons(root) {
    root.querySelectorAll("[data-regenerate-share-summary]").forEach(button => {
        button.addEventListener("click", () => {
            const runId = button.dataset.regenerateShareSummary;
            const run = (state.shareSummaryRuns.items || []).find(item => String(item.id) === runId);
            const windowLabel = run ? formatWindow(run.windowStart, run.windowEnd) : "本条报告的原统计窗口";
            if (window.confirm(`整体重新生成？\n统计窗口：${windowLabel}\n将用 AI 重写报告文字，并在 ParrotBox 发布为新的分享页：分享链接会变化，原分享页保留不动。`)) {
                regenerateShareSummary(runId);
            }
        });
    });
    root.querySelectorAll("[data-publish-share-summary]").forEach((button) => {
        button.addEventListener("click", () => publishShareSummary(button.dataset.publishShareSummary));
    });
    root.querySelectorAll("[data-regenerate-share-cover]").forEach((button) => {
        button.addEventListener("click", () => regenerateShareSummaryAsset(button.dataset.regenerateShareCover, "cover"));
    });
    root.querySelectorAll("[data-regenerate-share-narration]").forEach((button) => {
        button.addEventListener("click", () => regenerateShareSummaryAsset(button.dataset.regenerateShareNarration, "narration"));
    });
    root.querySelectorAll("[data-copy-url]").forEach((button) => {
        button.addEventListener("click", () => copyShareSummaryUrl(button.dataset.copyUrl));
    });
    root.querySelectorAll("[data-open-url]").forEach((button) => {
        button.addEventListener("click", () => openShareSummaryUrl(button.dataset.openUrl));
    });
    root.querySelectorAll("[data-view-share-image]").forEach((button) => {
        button.addEventListener("click", () => {
            openShareSummaryImageViewer(button.dataset.viewShareImage, button.dataset.viewShareImageTitle || "封面");
        });
    });
}

function openShareSummaryImageViewer(imageUrl, title) {
    if (!imageUrl) {
        return;
    }
    const viewer = document.getElementById("share-summary-image-viewer");
    const image = document.getElementById("share-summary-image-viewer-img");
    const titleNode = document.getElementById("share-summary-image-viewer-title");
    image.src = imageUrl;
    image.alt = title || "封面";
    titleNode.textContent = title || "封面";
    viewer.hidden = false;
    document.body.classList.add("modal-open");
    document.body.classList.add("share-summary-image-viewer-open");
    updateShareSummaryImageViewerLayout();
    document.getElementById("share-summary-image-viewer-close").focus({preventScroll: true});
}

export function closeShareSummaryImageViewer() {
    const viewer = document.getElementById("share-summary-image-viewer");
    const image = document.getElementById("share-summary-image-viewer-img");
    viewer.hidden = true;
    image.removeAttribute("src");
    image.alt = "";
    document.body.classList.remove("share-summary-image-viewer-open");
    if (document.querySelectorAll(".modal-shell:not([hidden]), .share-summary-image-viewer:not([hidden])").length === 0) {
        document.body.classList.remove("modal-open");
    }
}

export function updateShareSummaryImageViewerLayout() {
    const viewer = document.getElementById("share-summary-image-viewer");
    if (!viewer || viewer.hidden || !window.matchMedia("(max-width: 720px) and (orientation: portrait)").matches) {
        return;
    }
    const stage = viewer.querySelector(".share-summary-image-viewer-stage");
    if (!stage) {
        return;
    }
    const stageRect = stage.getBoundingClientRect();
    if (!stageRect.width || !stageRect.height) {
        return;
    }
    const imageWidth = Math.min(stageRect.height, stageRect.width * 1200 / 630);
    stage.style.setProperty("--share-summary-image-viewer-mobile-width", `${Math.floor(imageWidth)}px`);
}

export async function openShareSummaryRunDetail(runId) {
    const url = new URL(location.href);
    url.searchParams.set("report", runId);
    url.hash = "share-summary";
    history.replaceState(null, "", url);
    state.activeShareSummaryRunId = runId;
    state.shareSummaryDetailSignature = null;
    openModal("share-summary-run-modal");
    document.getElementById("share-summary-run-detail").innerHTML = `<p class="muted">正在读取详情...</p>`;
    setFeedback("share-summary-run-modal-feedback", "", "");
    try {
        await refreshShareSummaryRunDetail(runId);
        scheduleShareSummaryRefresh();
    } catch (error) {
        setFeedback("share-summary-run-modal-feedback", error.message, "is-error");
    }
}

export async function refreshShareSummaryRunDetail(runId) {
    const run = await fetchJson(`/api/admin/share-summary/runs/${encodeURIComponent(runId)}`);
    if (String(state.activeShareSummaryRunId) !== String(runId)) return;
    const wasBusy = state.activeShareSummaryBusy;
    state.activeShareSummaryBusy = shareSummaryBusy(run);
    if (wasBusy && !state.activeShareSummaryBusy) {
        setFeedback("share-summary-run-modal-feedback", run.pageStatus === "READY"
            ? "分享页已生成。"
            : "生成已结束，请查看分享页状态。", run.pageStatus === "READY" ? "is-success" : "");
    }
    const signature = JSON.stringify(run);
    if (signature === state.shareSummaryDetailSignature) return;
    state.shareSummaryDetailSignature = signature;
    const detail = document.getElementById("share-summary-run-detail");
    const audio = detail.querySelector("audio");
    const playback = audio ? {src: audio.getAttribute("src"), time: audio.currentTime, paused: audio.paused, rate: audio.playbackRate} : null;
    document.getElementById("share-summary-run-modal-title").textContent = `分享总结详情：${run.shareTitle || run.taskName || run.id}`;
    detail.innerHTML = renderShareSummaryRunDetail(run);
    bindShareSummaryAssetButtons(detail);
    restoreReportPlayback(detail.querySelector("audio"), playback);
}

export function restoreReportPlayback(audio, playback) {
    if (!audio || !playback || audio.getAttribute("src") !== playback.src) return;
    const restore = () => {
        audio.playbackRate = playback.rate;
        if (Number.isFinite(playback.time) && playback.time >= 0) {
            audio.currentTime = Number.isFinite(audio.duration) ? Math.min(playback.time, audio.duration) : playback.time;
        }
        if (!playback.paused) audio.play()?.catch(() => {});
    };
    if (audio.readyState >= 1) restore();
    else audio.addEventListener("loadedmetadata", restore, {once: true});
}

export function closeShareSummaryRunModal() {
    const url = new URL(location.href); url.searchParams.delete("report"); history.replaceState(null, "", url);
    closeModal("share-summary-run-modal");
    state.activeShareSummaryRunId = null;
    state.activeShareSummaryBusy = false;
    setFeedback("share-summary-run-modal-feedback", "", "");
}

function renderShareSummaryRunDetail(run) {
    return `
        <section class="summary-detail-section">
            <h4>报告预览</h4>
            <article class="summary-report summary-report-main summary-rendered">${run.reportHtml || renderSummaryReport(run.report || "尚无报告内容")}</article>
            <details><summary>查看原始 Markdown</summary><pre class="summary-report">${escapeHtml(run.report || "")}</pre></details>
        </section>
        <div class="summary-detail-grid">
            <div><b>文字状态</b><span>${renderRunStatus(run.status)}</span></div>
            <div><b>触发方式</b><span>${run.triggerType === "MANUAL" ? "手动执行" : "定时执行"}</span></div>
            <div><b>窗口</b><span>${escapeHtml(formatWindow(run.windowStart, run.windowEnd))}</span></div>
            <div><b>链接</b><span>${escapeHtml(run.inputLinkCount || 0)}</span></div>
            <div><b>AI Provider</b><span>${escapeHtml(run.aiProviderNames || "-")}</span></div>
            <div><b>AI 耗时</b><span>${escapeHtml(formatDuration(run.aiDurationMs))}</span></div>
        </div>
        ${renderShareSummaryStageTimings(run)}
        <section class="summary-detail-section">
            <div class="section-title-row">
                <h4>分享页</h4>
                <div class="row-actions">
                    ${renderShareLinkButtons(run)}
                    ${renderShareSummaryPageActionButtons(run)}
                </div>
            </div>
            ${renderSharePageDetail(run)}
        </section>
        <details class="summary-detail-section"><summary>整体重新生成</summary>
            <div class="row-actions">${renderRegenerationButton(run)}</div>
            <p class="muted">沿用本条报告的统计窗口，按当前任务提示词重写文字，再发布为新的 ParrotBox 分享页。ParrotBox 不能修改已发布页面的内容，所以分享链接会变化；原分享页保留在 ParrotBox，可在 ParrotBox 后台管理。文字重写失败时保留现有报告和分享页。</p>
            ${renderRegenerationState(run)}
        </details>
        ${run.errorMessage ? `<section class="summary-detail-section"><h4>错误信息</h4><pre class="summary-report is-error">${escapeHtml(run.errorMessage)}</pre></section>` : ""}
        <details class="summary-detail-section">
            <summary>提示词快照</summary>
            <pre class="summary-report summary-report-prompt">${escapeHtml(run.promptSnapshot || "")}</pre>
        </details>
    `;
}

function renderRegenerationState(run) {
    if (run.regenerationStatus === "RUNNING") {
        return `<p>状态：正在重写文字</p>`;
    }
    if (run.regenerationStatus === "SUCCESS") {
        return `<p>状态：文字已重写，已发布为新的分享页</p>`;
    }
    if (run.regenerationStatus === "FAILED") {
        return `<p class="is-error">状态：失败${run.regenerationError ? `：${escapeHtml(run.regenerationError)}` : ""}</p>`;
    }
    return "";
}

// One row per stage: text (AI) and the ParrotBox share page (requested → settled), plus their sum.
export function shareSummaryStageTimings(run) {
    const rows = [{
        stage: "文字",
        status: renderRunStatus(run.status),
        durationMs: Number(run.aiDurationMs || 0),
        detail: `${run.aiProviderNames || "-"} · ${formatTokenUsage(run.aiInputTokens, run.aiOutputTokens)}`
    }];
    const requestedAt = Number(run.publishRequestedAt || 0);
    const settledAt = Number(run.publishSettledAt || 0);
    const pageMs = requestedAt > 0 && settledAt >= requestedAt ? settledAt - requestedAt : 0;
    if (run.pageStatus && run.pageStatus !== "NOT_PUBLISHED") {
        rows.push({
            stage: "分享页",
            status: renderPageStatus(run.pageStatus),
            durationMs: pageMs,
            detail: `封面 ${assetStatusLabel(run.coverStatus)} · 朗读 ${assetStatusLabel(run.narrationStatus)}`
        });
    }
    const totalMs = rows.reduce((sum, row) => sum + (row.durationMs > 0 ? row.durationMs : 0), 0);
    return {rows, totalMs};
}

function renderShareSummaryStageTimings(run) {
    const {rows, totalMs} = shareSummaryStageTimings(run);
    return `
        <section class="summary-detail-section">
            <h4>阶段耗时</h4>
            <div class="table-wrap"><table class="summary-stage-table">
                <thead><tr><th>阶段</th><th>状态</th><th>耗时</th><th>说明</th></tr></thead>
                <tbody>
                    ${rows.map(row => `<tr><td>${escapeHtml(row.stage)}</td><td>${row.status}</td><td>${escapeHtml(formatDuration(row.durationMs))}</td><td>${escapeHtml(row.detail)}</td></tr>`).join("")}
                    <tr><td>整体</td><td></td><td>${escapeHtml(formatDuration(totalMs))}</td><td class="muted">文字与分享页耗时之和，不含等待手动操作的时间</td></tr>
                </tbody>
            </table></div>
        </section>`;
}

function safeUrl(url) {
    return url && /^https?:\/\//i.test(url) ? url : "";
}

function renderSharePageDetail(run) {
    const pageUrl = safeUrl(run.pageUrl);
    const coverUrl = safeUrl(run.coverUrl);
    const narrationUrl = safeUrl(run.narrationUrl);
    const title = run.shareTitle || "封面";
    const cover = coverUrl
        ? `<button type="button" class="share-summary-preview-button" data-view-share-image="${escapeAttribute(coverUrl)}" data-view-share-image-title="${escapeAttribute(title)}" aria-label="查看封面大图">
                <img class="share-summary-preview" src="${escapeAttribute(coverUrl)}" alt="">
            </button>`
        : `<div class="share-summary-preview-placeholder">${escapeHtml(run.coverStatus === "PENDING" || run.coverStatus === "GENERATING" ? "封面生成中" : "暂无封面")}</div>`;
    const narration = narrationUrl
        ? `<audio class="share-summary-page-audio" controls preload="metadata" src="${escapeAttribute(narrationUrl)}" aria-label="朗读音频"></audio>`
        : `<p class="muted">${escapeHtml(run.narrationStatus === "PENDING" || run.narrationStatus === "GENERATING" ? "朗读生成中" : "暂无朗读音频")}</p>`;
    return `
        <div class="share-summary-page-detail">
            ${cover}
            ${narration}
        </div>
        <div class="summary-detail-grid">
            <div><b>发布状态</b><span>${renderPageStatus(run.pageStatus)}</span></div>
            <div><b>封面</b><span>${escapeHtml(assetStatusLabel(run.coverStatus))}</span></div>
            <div><b>朗读</b><span>${escapeHtml(assetStatusLabel(run.narrationStatus))}</span></div>
            <div><b>分享链接</b><span class="url-cell">${pageUrl ? `<a href="${escapeAttribute(pageUrl)}" target="_blank" rel="noopener noreferrer">${escapeHtml(pageUrl)}</a>` : "-"}</span></div>
            <div><b>发布时间</b><span>${escapeHtml(run.publishRequestedAt ? formatTimestamp(run.publishRequestedAt) : "-")}</span></div>
            <div><b>完成时间</b><span>${escapeHtml(run.publishSettledAt ? formatTimestamp(run.publishSettledAt) : "-")}</span></div>
            <div><b>错误</b><span>${escapeHtml(run.publishError || "-")}</span></div>
        </div>
        ${run.pageStatus && run.pageStatus !== "NOT_PUBLISHED" ? "" : `<p class="muted">尚未发布到 ParrotBox。${state.parrotBoxConfig?.configured ? "" : "请先在“定时任务与配置”中填写 ParrotBox 配置。"}</p>`}
    `;
}

function renderSummaryReport(value) {
    return linkifySummaryText(escapeHtml(value));
}

function linkifySummaryText(value) {
    let rendered = value.replace(/\[([^\]]+)]\((https?:\/\/[^\s)]+)\)/g, (_match, label, url) => linkHtml(url, label));
    rendered = rendered
        .split(/(<a\b[^>]*>.*?<\/a>)/g)
        .map((part) => part.startsWith("<a ") ? part : linkifyPlainUrls(part))
        .join("");
    return rendered;
}

function linkifyPlainUrls(value) {
    return value.replace(/(?<!["'=])(https?:\/\/[^\s<]+)/g, (match) => {
        const url = stripTrailingUrlPunctuation(match);
        return `${linkHtml(url, url)}${match.slice(url.length)}`;
    });
}

function stripTrailingUrlPunctuation(value) {
    return value.replace(/[.,;:!?，。；：！？]+$/g, "");
}

function linkHtml(escapedUrl, escapedLabel) {
    return `<a href="${escapedUrl}" target="_blank" rel="noreferrer">${escapedLabel}</a>`;
}
