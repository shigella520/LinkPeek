package io.github.shigella520.linkpeek.server.admin.service;

/** A scheduled or manual share summary run finished its text with status SUCCESS. */
public record ShareSummaryTextSucceededEvent(long runId) {
}
