package io.github.shigella520.linkpeek.server.admin.model;

public class ShareSummaryRunRecord {
    private Long id;
    private long taskId;
    private String taskName;
    private String triggerType;
    private String periodType;
    private long windowStart;
    private long windowEnd;
    private String status;
    private int linkCount;
    private int uniqueLinkCount;
    private int inputLinkCount;
    private String promptSnapshot;
    private String aiProviderNames;
    private long aiDurationMs;
    private Long aiInputTokens;
    private Long aiOutputTokens;

    public Long getAiInputTokens() { return aiInputTokens; }
    public void setAiInputTokens(Long aiInputTokens) { this.aiInputTokens = aiInputTokens; }
    public Long getAiOutputTokens() { return aiOutputTokens; }
    public void setAiOutputTokens(Long aiOutputTokens) { this.aiOutputTokens = aiOutputTokens; }
    private String report;
    private String reportHtml;

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public String getReportHtml() { return reportHtml; }
    public void setReportHtml(String value) { reportHtml = value; }
    private String errorMessage;
    private long startedAt;
    private Long finishedAt;
    // ParrotBox share page, see ShareSummaryPageStatus. Asset statuses mirror ParrotBox in upper case
    // (SKIPPED, PENDING, GENERATING, READY, FAILED).
    private String pageId;
    private String pageUrl;
    private String pageStatus;
    private String coverStatus;
    private String coverUrl;
    private String narrationStatus;
    private String narrationUrl;
    private String publishError;
    private Long publishRequestedAt;
    private Long publishSettledAt;
    // "整体重新生成": RUNNING, SUCCESS or FAILED; null when never requested.
    private String regenerationStatus;
    private String regenerationError;
    private String regenerationRequestKey;
    // Not persisted: default share title (ShareSummaryReportTitles) for display and publishing.
    private String shareTitle;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public long getTaskId() {
        return taskId;
    }

    public void setTaskId(long taskId) {
        this.taskId = taskId;
    }

    public String getTaskName() {
        return taskName;
    }

    public void setTaskName(String taskName) {
        this.taskName = taskName;
    }

    public String getTriggerType() {
        return triggerType;
    }

    public void setTriggerType(String triggerType) {
        this.triggerType = triggerType;
    }

    public String getPeriodType() {
        return periodType;
    }

    public void setPeriodType(String periodType) {
        this.periodType = periodType;
    }

    public long getWindowStart() {
        return windowStart;
    }

    public void setWindowStart(long windowStart) {
        this.windowStart = windowStart;
    }

    public long getWindowEnd() {
        return windowEnd;
    }

    public void setWindowEnd(long windowEnd) {
        this.windowEnd = windowEnd;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public int getLinkCount() {
        return linkCount;
    }

    public void setLinkCount(int linkCount) {
        this.linkCount = linkCount;
    }

    public int getUniqueLinkCount() {
        return uniqueLinkCount;
    }

    public void setUniqueLinkCount(int uniqueLinkCount) {
        this.uniqueLinkCount = uniqueLinkCount;
    }

    public int getInputLinkCount() {
        return inputLinkCount;
    }

    public void setInputLinkCount(int inputLinkCount) {
        this.inputLinkCount = inputLinkCount;
    }

    public String getPromptSnapshot() {
        return promptSnapshot;
    }

    public void setPromptSnapshot(String promptSnapshot) {
        this.promptSnapshot = promptSnapshot;
    }

    public String getAiProviderNames() {
        return aiProviderNames;
    }

    public void setAiProviderNames(String aiProviderNames) {
        this.aiProviderNames = aiProviderNames;
    }

    public long getAiDurationMs() {
        return aiDurationMs;
    }

    public void setAiDurationMs(long aiDurationMs) {
        this.aiDurationMs = aiDurationMs;
    }

    public String getReport() {
        return report;
    }

    public void setReport(String report) {
        this.report = report;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public void setErrorMessage(String errorMessage) {
        this.errorMessage = errorMessage;
    }

    public long getStartedAt() {
        return startedAt;
    }

    public void setStartedAt(long startedAt) {
        this.startedAt = startedAt;
    }

    public Long getFinishedAt() {
        return finishedAt;
    }

    public void setFinishedAt(Long finishedAt) {
        this.finishedAt = finishedAt;
    }

    public String getPageId() {
        return pageId;
    }

    public void setPageId(String pageId) {
        this.pageId = pageId;
    }

    public String getPageUrl() {
        return pageUrl;
    }

    public void setPageUrl(String pageUrl) {
        this.pageUrl = pageUrl;
    }

    public String getPageStatus() {
        return pageStatus;
    }

    public void setPageStatus(String pageStatus) {
        this.pageStatus = pageStatus;
    }

    public String getCoverStatus() {
        return coverStatus;
    }

    public void setCoverStatus(String coverStatus) {
        this.coverStatus = coverStatus;
    }

    public String getCoverUrl() {
        return coverUrl;
    }

    public void setCoverUrl(String coverUrl) {
        this.coverUrl = coverUrl;
    }

    public String getNarrationStatus() {
        return narrationStatus;
    }

    public void setNarrationStatus(String narrationStatus) {
        this.narrationStatus = narrationStatus;
    }

    public String getNarrationUrl() {
        return narrationUrl;
    }

    public void setNarrationUrl(String narrationUrl) {
        this.narrationUrl = narrationUrl;
    }

    public String getPublishError() {
        return publishError;
    }

    public void setPublishError(String publishError) {
        this.publishError = publishError;
    }

    public Long getPublishRequestedAt() {
        return publishRequestedAt;
    }

    public void setPublishRequestedAt(Long publishRequestedAt) {
        this.publishRequestedAt = publishRequestedAt;
    }

    public Long getPublishSettledAt() {
        return publishSettledAt;
    }

    public void setPublishSettledAt(Long publishSettledAt) {
        this.publishSettledAt = publishSettledAt;
    }

    public String getRegenerationStatus() {
        return regenerationStatus;
    }

    public void setRegenerationStatus(String regenerationStatus) {
        this.regenerationStatus = regenerationStatus;
    }

    public String getRegenerationError() {
        return regenerationError;
    }

    public void setRegenerationError(String regenerationError) {
        this.regenerationError = regenerationError;
    }

    @com.fasterxml.jackson.annotation.JsonIgnore
    public String getRegenerationRequestKey() {
        return regenerationRequestKey;
    }

    public void setRegenerationRequestKey(String regenerationRequestKey) {
        this.regenerationRequestKey = regenerationRequestKey;
    }

    public String getShareTitle() {
        return shareTitle;
    }

    public void setShareTitle(String shareTitle) {
        this.shareTitle = shareTitle;
    }
}
