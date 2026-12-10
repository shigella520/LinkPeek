// Share summary report list: statuses, actions and ParrotBox publishing.
import {fetchJson} from "../../core/api.js";
import {escapeAttribute, escapeHtml, formatShortTimestamp, formatTimestamp} from "../../core/format.js";
import {state} from "../../core/state.js";
import {confirmDangerAction, resetDangerAction, setFeedback} from "../../core/ui.js";
import {
    closeParrotBoxConfigModal,
    loadParrotBoxConfig,
    openParrotBoxConfigModal,
    saveParrotBoxConfig,
    testParrotBoxConfig,
} from "./parrotbox-config.js";
import {
    bindShareSummaryAssetButtons,
    closeShareSummaryImageViewer,
    closeShareSummaryRunModal,
    openShareSummaryRunDetail,
    refreshShareSummaryRunDetail,
    updateShareSummaryImageViewerLayout,
} from "./run-detail.js";
import {
    closeShareSummaryTaskModal,
    loadShareSummaryTasks,
    openShareSummaryTaskModalForCreate,
    saveShareSummaryTask,
    updateShareSummaryPeriodFields,
} from "./tasks.js";

export function bindShareSummary() {
    document.querySelectorAll("[data-summary-view]").forEach(button => {
        button.addEventListener("click", () => setSummaryView(button.dataset.summaryView));
    });
    setSummaryView(new URLSearchParams(location.search).get("summaryView") || "reports", false);
    document.getElementById("share-summary-new-button").addEventListener("click", openShareSummaryTaskModalForCreate);
    document.getElementById("share-summary-parrotbox-config-button").addEventListener("click", openParrotBoxConfigModal);
    document.getElementById("share-summary-parrotbox-config-cancel-button").addEventListener("click", closeParrotBoxConfigModal);
    document.getElementById("share-summary-parrotbox-config-test-button").addEventListener("click", testParrotBoxConfig);
    document.getElementById("share-summary-parrotbox-config-form").addEventListener("submit", saveParrotBoxConfig);
    document.getElementById("share-summary-task-cancel-button").addEventListener("click", closeShareSummaryTaskModal);
    document.getElementById("share-summary-run-cancel-button").addEventListener("click", closeShareSummaryRunModal);
    document.getElementById("share-summary-task-period").addEventListener("change", updateShareSummaryPeriodFields);
    document.getElementById("share-summary-task-period-selection-mode").addEventListener("change", updateShareSummaryPeriodFields);
    document.getElementById("share-summary-task-run-time").addEventListener("input", updateShareSummaryPeriodFields);
    document.getElementById("share-summary-task-day-of-week").addEventListener("change", updateShareSummaryPeriodFields);
    document.getElementById("share-summary-task-form").addEventListener("submit", saveShareSummaryTask);
    document.getElementById("share-summary-refresh-runs").addEventListener("click", async () => {
        await loadShareSummaryRuns();
    });
    document.getElementById("share-summary-run-filter-form").addEventListener("change", async () => {
        state.shareSummaryRuns.page = 1;
        await loadShareSummaryRuns();
    });
    document.getElementById("share-summary-run-prev").addEventListener("click", async () => {
        if (state.shareSummaryRuns.page <= 1) {
            return;
        }
        state.shareSummaryRuns.page -= 1;
        await loadShareSummaryRuns();
    });
    document.getElementById("share-summary-run-next").addEventListener("click", async () => {
        if (state.shareSummaryRuns.totalPages > 0 && state.shareSummaryRuns.page >= state.shareSummaryRuns.totalPages) {
            return;
        }
        state.shareSummaryRuns.page += 1;
        await loadShareSummaryRuns();
    });
    document.getElementById("share-summary-image-viewer-close").addEventListener("click", closeShareSummaryImageViewer);
    document.getElementById("share-summary-image-viewer").addEventListener("click", (event) => {
        if (event.target === event.currentTarget) {
            closeShareSummaryImageViewer();
        }
    });
    document.getElementById("share-summary-image-viewer-img").addEventListener("load", updateShareSummaryImageViewerLayout);
    window.addEventListener("resize", updateShareSummaryImageViewerLayout);
}

function setSummaryView(view, updateUrl = true) {
    const selected = view === "tasks" ? "tasks" : "reports";
    for (const name of ["reports", "tasks"]) {
        document.getElementById(`summary-${name}-panel`).hidden = selected !== name;
        document.getElementById(`summary-${name}-tab`).setAttribute("aria-selected", String(selected === name));
    }
    if (updateUrl) {
        const url = new URL(location.href);
        url.searchParams.set("summaryView", selected);
        history.replaceState(null, "", url);
    }
}

export async function loadShareSummary() {
    await loadParrotBoxConfig();
    await loadShareSummaryTasks();
    await loadShareSummaryRuns();
}

export async function loadShareSummaryRuns() {
    const request = (state.requests.loadShareSummaryRuns || 0) + 1;
    state.requests.loadShareSummaryRuns = request;
    const params = new URLSearchParams();
    params.set("page", String(state.shareSummaryRuns.page || 1));
    params.set("size", document.getElementById("share-summary-run-size").value || "20");
    const taskId = document.getElementById("share-summary-run-filter-task").value;
    const status = document.getElementById("share-summary-run-filter-status").value;
    const triggerType = document.getElementById("share-summary-run-filter-trigger").value;
    if (taskId) {
        params.set("taskId", taskId);
    }
    if (status) {
        params.set("status", status);
    }
    if (triggerType) {
        params.set("triggerType", triggerType);
    }

    setFeedback("share-summary-history-feedback", "正在读取分享总结记录...", "");
    try {
        const result = await fetchJson(`/api/admin/share-summary/runs?${params.toString()}`);
        if (state.requests.loadShareSummaryRuns !== request) return;
        state.shareSummaryRuns = result;
        scheduleShareSummaryRefresh();
        renderShareSummaryRuns();
        setFeedback("share-summary-history-feedback", `已加载 ${state.shareSummaryRuns.items.length} 条，共 ${state.shareSummaryRuns.total} 条。`, "is-success");
    } catch (error) {
        if (state.requests.loadShareSummaryRuns !== request) return;
        setFeedback("share-summary-history-feedback", error.message, "is-error");
    }
}

function renderShareSummaryRuns() {
    const payload = state.shareSummaryRuns || {};
    const items = Array.isArray(payload.items) ? payload.items : [];
    const body = document.getElementById("share-summary-run-table");
    if (!items.length) {
        body.innerHTML = `<tr><td colspan="4" class="muted">暂无分享总结记录</td></tr>`;
    } else {
        body.innerHTML = items.map(run => `
            <tr class="share-summary-run-row">
                <td data-label="报告"><strong>${escapeHtml(run.shareTitle || run.taskName || "分享总结")}</strong>
                    <div class="keyline">${escapeHtml(run.taskName || "")} · ${run.triggerType === "MANUAL" ? "手动" : "定时"} · ${escapeHtml(run.inputLinkCount || 0)} 条链接</div>
                    <div class="keyline">${escapeHtml(formatTimestamp(run.startedAt))}</div></td>
                <td data-label="统计窗口" class="summary-window-cell">${renderSummaryWindow(run.windowStart, run.windowEnd)}</td>
                <td data-label="生成状态">${renderShareSummaryStages(run)}${renderRunErrorHint(run.errorMessage || run.regenerationError || run.publishError)}</td>
                <td data-label="操作" class="share-summary-run-action-cell">${renderShareSummaryRunActions(run)}</td>
            </tr>`).join("");
    }
    body.querySelectorAll("[data-view-share-run]").forEach((button) => {
        button.addEventListener("click", () => openShareSummaryRunDetail(button.dataset.viewShareRun));
    });
    body.querySelectorAll("[data-delete-share-run]").forEach((button) => {
        button.addEventListener("click", async () => deleteShareSummaryRun(button));
    });
    bindShareSummaryAssetButtons(body);
    renderShareSummaryRunPagination(payload);
}

export function renderShareSummaryStages(run) {
    return `<div class="summary-stage-list">
        <span>文字 ${renderRunStatus(run.status)}</span>
        <span>分享页 ${renderPageStatus(run.pageStatus)}${run.pageStatus && run.pageStatus !== "NOT_PUBLISHED"
            ? `<span class="keyline">封面 ${escapeHtml(assetStatusLabel(run.coverStatus))} · 朗读 ${escapeHtml(assetStatusLabel(run.narrationStatus))}</span>` : ""}</span>
        ${run.regenerationStatus === "RUNNING" ? `<span>整体重新生成：正在重写文字</span>` : ""}
        ${run.regenerationStatus === "FAILED" ? `<span>整体重新生成：失败</span>` : ""}
    </div>`;
}

async function deleteShareSummaryRun(button) {
    if (!confirmDangerAction(button, "确认删除")) {
        return;
    }
    const runId = button.dataset.deleteShareRun;
    button.disabled = true;
    setFeedback("share-summary-history-feedback", "正在删除分享总结记录...", "");
    try {
        const result = await fetchJson(`/api/admin/share-summary/runs/${encodeURIComponent(runId)}`, {method: "DELETE"});
        if (state.activeShareSummaryRunId && String(state.activeShareSummaryRunId) === String(runId)) {
            closeShareSummaryRunModal(false);
        }
        await reloadShareSummaryRunsAfterDelete();
        setFeedback("share-summary-history-feedback", result?.pageDeleted
            ? "分享总结记录和 ParrotBox 分享页已删除。"
            : "分享总结记录已删除。", "is-success");
    } catch (error) {
        resetDangerAction(button);
        button.disabled = false;
        setFeedback("share-summary-history-feedback", error.message, "is-error");
    }
}

async function reloadShareSummaryRunsAfterDelete() {
    const remainingItems = Math.max(0, (state.shareSummaryRuns.items || []).length - 1);
    if (remainingItems === 0 && state.shareSummaryRuns.page > 1) {
        state.shareSummaryRuns.page -= 1;
    }
    await loadShareSummaryRuns();
}

// A run is busy while its text, its share page or a full regeneration is in progress.
export function shareSummaryBusy(run) {
    return run.status === "RUNNING" || run.pageStatus === "PUBLISHING" || run.regenerationStatus === "RUNNING";
}

export function canPublishShareSummary(run) {
    return run.status === "SUCCESS" && !shareSummaryBusy(run)
        && (!run.pageStatus || run.pageStatus === "NOT_PUBLISHED" || run.pageStatus === "FAILED");
}

export function canRegenerateShareSummaryAssets(run) {
    return Boolean(run.pageId) && !shareSummaryBusy(run);
}

export function renderRegenerationButton(run) {
    return `<button type="button" class="secondary" data-regenerate-share-summary="${escapeAttribute(run.id)}" ${shareSummaryBusy(run) ? "disabled" : ""}>整体重新生成</button>`;
}

export function renderShareSummaryPageActionButtons(run) {
    const assets = canRegenerateShareSummaryAssets(run) ? "" : "disabled";
    return `<button type="button" class="secondary" data-publish-share-summary="${escapeAttribute(run.id)}" ${canPublishShareSummary(run) ? "" : "disabled"}>发布到 ParrotBox</button>
        <button type="button" class="secondary" data-regenerate-share-cover="${escapeAttribute(run.id)}" ${assets}>重新生成封面</button>
        <button type="button" class="secondary" data-regenerate-share-narration="${escapeAttribute(run.id)}" ${assets}>重新生成朗读</button>`;
}

export function renderShareLinkButtons(run) {
    const url = run.pageUrl || "";
    return `<button type="button" class="secondary" data-copy-url="${escapeAttribute(url)}" ${url ? "" : "disabled"}>复制分享链接</button>
        <button type="button" class="secondary" data-open-url="${escapeAttribute(url)}" ${url ? "" : "disabled"}>打开分享页</button>`;
}

export function renderShareSummaryRunActions(run) {
    return `<div class="row-actions share-summary-run-actions">
        <button type="button" class="secondary" data-view-share-run="${escapeAttribute(run.id)}">查看</button>
        <details class="summary-action-menu"><summary>分享</summary><div class="summary-action-options">
            ${renderShareLinkButtons(run)}
            ${run.pageUrl ? "" : '<span class="keyline">发布到 ParrotBox 后可分享</span>'}
        </div></details>
        <details class="summary-action-menu"><summary>更多</summary><div class="summary-action-options">
            ${renderShareSummaryPageActionButtons(run)}
            ${renderRegenerationButton(run)}
            <button type="button" class="danger" data-delete-share-run="${escapeAttribute(run.id)}" ${shareSummaryBusy(run) ? "disabled" : ""}>删除报告</button>
        </div></details>
    </div>`;
}

function renderShareSummaryRunPagination(payload) {
    const page = Number(payload.page || 1);
    const totalPages = Number(payload.totalPages || 0);
    const total = Number(payload.total || 0);
    document.getElementById("share-summary-run-page-info").textContent = totalPages > 0
            ? `第 ${page} / ${totalPages} 页 · ${total} 条`
            : "暂无记录";
    document.getElementById("share-summary-run-prev").disabled = page <= 1;
    document.getElementById("share-summary-run-next").disabled = totalPages === 0 || page >= totalPages;
}

export function renderRunStatus(status) {
    const normalized = status || "-";
    const className = normalized === "SUCCESS" ? "is-success" : normalized === "FAILED" ? "is-warning" : "";
    const labels = {SUCCESS: "已完成", RUNNING: "生成中", EMPTY: "无可总结内容", FAILED: "失败", SKIPPED: "已跳过"};
    return `<span class="status-pill ${className}" title="${escapeAttribute(normalized)}">${escapeHtml(labels[normalized] || normalized)}</span>`;
}

export function renderPageStatus(status) {
    const normalized = status || "NOT_PUBLISHED";
    const className = normalized === "READY" ? "is-success" : ["FAILED", "PARTIAL"].includes(normalized) ? "is-warning" : "";
    const labels = {NOT_PUBLISHED: "未发布", PUBLISHING: "生成中", READY: "已就绪", PARTIAL: "部分完成", FAILED: "失败"};
    return `<span class="status-pill ${className}" title="${escapeAttribute(normalized)}">${escapeHtml(labels[normalized] || normalized)}</span>`;
}

export function assetStatusLabel(status) {
    return {SKIPPED: "未生成", PENDING: "排队中", GENERATING: "生成中", READY: "已完成", FAILED: "失败"}[status] || "-";
}

function renderSummaryWindow(start, end) {
    return `
        <div class="window-range">
            <span>${escapeHtml(formatShortTimestamp(start))}</span>
            <span>${escapeHtml(formatShortTimestamp(end))}</span>
        </div>
    `;
}

// 整体重新生成: one submission at a time, each with its own Idempotency-Key.
export async function regenerateShareSummary(runId) {
    if (state.shareSummarySubmitting) return;
    state.shareSummarySubmitting = true;
    document.querySelectorAll("[data-regenerate-share-summary]").forEach(button => { button.disabled = true; });
    setFeedback("share-summary-history-feedback", "正在提交整体重新生成...", "");
    try {
        await fetchJson(`/api/admin/share-summary/runs/${encodeURIComponent(runId)}/regenerate`, {
            method: "POST",
            headers: {Accept: "application/json", "Content-Type": "application/json", "Idempotency-Key": crypto.randomUUID()}
        });
        await loadShareSummaryRuns();
        await openShareSummaryRunDetail(runId);
        setFeedback("share-summary-run-modal-feedback", "已提交。文字重写成功后会发布为新的分享页，分享链接会变化；原分享页保留在 ParrotBox。", "is-success");
    } catch (error) {
        setFeedback("share-summary-history-feedback", error.message, "is-error");
        setFeedback("share-summary-run-modal-feedback", error.message, "is-error");
    } finally {
        state.shareSummarySubmitting = false;
        // Refresh eligibility from server state after both successful and failed admission.
        await loadShareSummaryRuns();
        if (state.activeShareSummaryRunId) refreshShareSummaryRunDetail(state.activeShareSummaryRunId).catch(() => {});
    }
}

export async function publishShareSummary(runId) {
    await submitPageAction(runId, "publish", "正在发布到 ParrotBox...", "已提交发布，分享页生成后自动更新状态。");
}

export async function regenerateShareSummaryAsset(runId, asset) {
    const label = asset === "cover" ? "封面" : "朗读";
    await submitPageAction(runId, `${asset}/regenerate`, `正在请求重新生成${label}...`,
        `已请求重新生成${label}，分享链接不变，新${label}生成前继续展示旧版本。`);
}

async function submitPageAction(runId, path, pendingMessage, successMessage) {
    if (!runId) {
        return;
    }
    setFeedback("share-summary-history-feedback", pendingMessage, "");
    try {
        await fetchJson(`/api/admin/share-summary/runs/${encodeURIComponent(runId)}/${path}`, {method: "POST"});
        await loadShareSummaryRuns();
        if (state.activeShareSummaryRunId && String(state.activeShareSummaryRunId) === String(runId)) {
            await refreshShareSummaryRunDetail(runId);
            setFeedback("share-summary-run-modal-feedback", successMessage, "is-success");
        }
        setFeedback("share-summary-history-feedback", successMessage, "is-success");
    } catch (error) {
        setFeedback("share-summary-history-feedback", error.message, "is-error");
        setFeedback("share-summary-run-modal-feedback", error.message, "is-error");
    }
}

export function scheduleShareSummaryRefresh() {
    window.clearTimeout(state.shareSummaryRefreshTimer);
    const busy = (state.shareSummaryRuns.items || []).some(shareSummaryBusy);
    if (!busy && !(state.activeShareSummaryRunId && state.activeShareSummaryBusy)) return;
    state.shareSummaryRefreshTimer = window.setTimeout(async () => {
        try {
            await loadShareSummaryRuns();
            if (state.activeShareSummaryRunId) await refreshShareSummaryRunDetail(state.activeShareSummaryRunId);
        } catch (error) {
            setFeedback("share-summary-history-feedback", error.message, "is-error");
        } finally {
            scheduleShareSummaryRefresh();
        }
    }, 3000);
}

export async function copyShareSummaryUrl(url) {
    if (!url) {
        return;
    }
    try {
        await navigator.clipboard.writeText(url);
        setFeedback("share-summary-history-feedback", "链接已复制。", "is-success");
        setFeedback("share-summary-run-modal-feedback", "链接已复制。", "is-success");
    } catch (error) {
        window.prompt("复制链接", url);
    }
}

export function openShareSummaryUrl(url) {
    if (url && /^https?:\/\//i.test(url)) {
        window.open(url, "_blank", "noopener");
    }
}

function renderRunErrorHint(errorMessage) {
    if (!errorMessage) {
        return "";
    }
    return `<div class="keyline summary-error-hint" title="${escapeAttribute(errorMessage)}">${escapeHtml(errorMessage)}</div>`;
}
