package io.github.shigella520.linkpeek.server.admin.model;

/**
 * Publishing state of a share summary run's ParrotBox share page ({@code share_summary_run.page_status}).
 *
 * <ul>
 *     <li>{@link #NOT_PUBLISHED}: no page was requested (ParrotBox not configured, auto publish off,
 *     or a report from before the ParrotBox migration).</li>
 *     <li>{@link #PUBLISHING}: a page is being created, or the page exists and its cover or narration is
 *     still pending/generating on ParrotBox. Only one publish operation per run runs at a time.</li>
 *     <li>{@link #READY}: the page exists, its cover is ready and the narration is ready or skipped.</li>
 *     <li>{@link #PARTIAL}: the page exists and something can be shared, but not everything succeeded:
 *     the cover is ready and the narration failed (or timed out), or the cover is not ready while an
 *     older cover or the narration is still available.</li>
 *     <li>{@link #FAILED}: no usable page: creating the page failed, the page is gone, revoked or
 *     expired on ParrotBox, or neither a cover nor a narration is available after settling.</li>
 * </ul>
 */
public enum ShareSummaryPageStatus {
    NOT_PUBLISHED,
    PUBLISHING,
    READY,
    PARTIAL,
    FAILED
}
