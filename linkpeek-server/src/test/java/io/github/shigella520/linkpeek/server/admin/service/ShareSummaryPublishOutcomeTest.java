package io.github.shigella520.linkpeek.server.admin.service;

import io.github.shigella520.linkpeek.server.admin.model.ShareSummaryPageStatus;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Final page status rules for settled (or timed out) ParrotBox pages. */
class ShareSummaryPublishOutcomeTest {
    private static final String COVER_URL = "https://pb.example/p/x/cover.png?v=1";
    private static final String AUDIO_URL = "https://pb.example/p/x/audio.mp3?v=1";

    @Test
    void readyCoverWithReadyOrSkippedNarrationIsReady() {
        for (String narration : new String[]{"READY", "SKIPPED"}) {
            ShareSummaryPublishService.Outcome outcome = outcome("active", asset("READY", COVER_URL, null), asset(narration, null, null), false);
            assertEquals(ShareSummaryPageStatus.READY, outcome.status());
            assertNull(outcome.errorMessage());
        }
    }

    @Test
    void failedRegenerationThatKeepsTheOldCoverIsPartial() {
        ShareSummaryPublishService.Outcome outcome = outcome("active", asset("FAILED", COVER_URL, "provider down"), asset("READY", AUDIO_URL, null), false);
        assertEquals(ShareSummaryPageStatus.PARTIAL, outcome.status());
        assertEquals("CoverFailed", outcome.errorType());
        assertEquals("封面生成失败：provider down", outcome.errorMessage());
    }

    @Test
    void skippedCoverWithNarrationIsPartialAndWithoutAnyAssetFailed() {
        assertEquals(ShareSummaryPageStatus.PARTIAL,
                outcome("active", asset("SKIPPED", null, "Image provider is not configured."), asset("READY", AUDIO_URL, null), false).status());
        ShareSummaryPublishService.Outcome nothing = outcome("active", asset("SKIPPED", null, "Not requested."), asset("SKIPPED", null, null), false);
        assertEquals(ShareSummaryPageStatus.FAILED, nothing.status());
        assertEquals("CoverSkipped", nothing.errorType());
        assertEquals("封面未生成：Not requested.", nothing.errorMessage());
    }

    @Test
    void revokedOrExpiredPagesFail() {
        assertEquals("PageRevoked", outcome("revoked", asset("READY", COVER_URL, null), asset("READY", AUDIO_URL, null), false).errorType());
        assertEquals(ShareSummaryPageStatus.FAILED, outcome("expired", asset("READY", COVER_URL, null), asset("READY", AUDIO_URL, null), false).status());
    }

    @Test
    void assetsStillGeneratingAtTheDeadlineCountAsTimedOut() {
        ShareSummaryPublishService.Outcome outcome = outcome("active", asset("READY", COVER_URL, null), asset("GENERATING", null, null), true);
        assertEquals(ShareSummaryPageStatus.PARTIAL, outcome.status());
        assertEquals("PublishTimeout", outcome.errorType());
        assertEquals("等待 ParrotBox 生成超时：朗读生成超时", outcome.errorMessage());
    }

    private static ShareSummaryPublishService.Outcome outcome(String lifecycle, ParrotBoxClient.Asset cover, ParrotBoxClient.Asset narration, boolean timedOut) {
        return ShareSummaryPublishService.outcome(new ParrotBoxClient.PageView("x", "https://pb.example/p/x", "t", lifecycle, !timedOut, cover, narration), timedOut);
    }

    private static ParrotBoxClient.Asset asset(String status, String url, String error) {
        return new ParrotBoxClient.Asset(status, url, error, false);
    }
}
