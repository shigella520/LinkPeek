import {test} from "node:test";
import assert from "node:assert/strict";
import {installFakeDom, installFakeFetch} from "./support/fake-dom.mjs";
import {state} from "../../main/resources/static/admin/js/core/state.js";
import {
    publishShareSummary,
    regenerateShareSummary,
    regenerateShareSummaryAsset,
    renderShareSummaryRunActions,
    renderShareSummaryStages,
} from "../../main/resources/static/admin/js/features/share-summary/runs.js";
import {
    fillParrotBoxConfigForm,
    parrotBoxConfigPayload,
    validateParrotBoxConfig,
} from "../../main/resources/static/admin/js/features/share-summary/parrotbox-config.js";

const button = (html, attribute) => html.match(new RegExp(`<button[^>]*${attribute}[^>]*>`))[0];
const enabled = (html, attribute) => !/\sdisabled/.test(button(html, attribute));

test("share page actions follow the publishing state", () => {
    const unpublished = renderShareSummaryRunActions({id: 1, status: "SUCCESS", pageStatus: "NOT_PUBLISHED"});
    assert.equal(enabled(unpublished, "data-publish-share-summary"), true);
    assert.equal(enabled(unpublished, "data-regenerate-share-cover"), false);
    assert.equal(enabled(unpublished, "data-regenerate-share-narration"), false);
    assert.equal(enabled(unpublished, "data-copy-url"), false);
    assert.equal(enabled(unpublished, "data-open-url"), false);
    assert.match(unpublished, /发布到 ParrotBox 后可分享/);

    const ready = renderShareSummaryRunActions({id: 2, status: "SUCCESS", pageStatus: "READY", pageId: "p1",
        pageUrl: "http://192.168.31.75:8080/p/p1"});
    assert.equal(enabled(ready, "data-publish-share-summary"), false);
    assert.equal(enabled(ready, "data-regenerate-share-cover"), true);
    assert.equal(enabled(ready, "data-regenerate-share-narration"), true);
    assert.match(button(ready, "data-copy-url"), /data-copy-url="http:\/\/192\.168\.31\.75:8080\/p\/p1"/);
    assert.equal(enabled(ready, "data-open-url"), true);

    // A failed publish can be retried; reports whose text failed cannot be published.
    assert.equal(enabled(renderShareSummaryRunActions({id: 3, status: "SUCCESS", pageStatus: "FAILED"}), "data-publish-share-summary"), true);
    assert.equal(enabled(renderShareSummaryRunActions({id: 4, status: "FAILED", pageStatus: "NOT_PUBLISHED"}), "data-publish-share-summary"), false);
});

test("a publishing or regenerating report blocks every page action and deletion", () => {
    for (const run of [
        {id: 1, status: "SUCCESS", pageStatus: "PUBLISHING", pageId: "p1", pageUrl: "https://pb.example/p/p1"},
        {id: 1, status: "SUCCESS", pageStatus: "READY", pageId: "p1", regenerationStatus: "RUNNING"},
        {id: 1, status: "RUNNING"}
    ]) {
        const html = renderShareSummaryRunActions(run);
        for (const attribute of ["data-publish-share-summary", "data-regenerate-share-cover", "data-regenerate-share-narration",
            "data-regenerate-share-summary", "data-delete-share-run"]) {
            assert.equal(enabled(html, attribute), false, `${attribute} for ${JSON.stringify(run)}`);
        }
    }
});

test("stages show text and share page with cover and narration sub-status", () => {
    const html = renderShareSummaryStages({status: "SUCCESS", pageStatus: "PARTIAL", coverStatus: "READY", narrationStatus: "FAILED"});
    assert.match(html, /文字 <span class="status-pill is-success"[^>]*>已完成/);
    assert.match(html, /分享页 <span class="status-pill is-warning"[^>]*>部分完成/);
    assert.match(html, /封面 已完成 · 朗读 失败/);
    assert.doesNotMatch(renderShareSummaryStages({status: "SUCCESS", pageStatus: "NOT_PUBLISHED"}), /封面/);
    assert.match(renderShareSummaryStages({status: "SUCCESS", regenerationStatus: "RUNNING"}), /正在重写文字/);
});

test("double-click regenerates once with an idempotency key and releases the guard", async () => {
    installFakeDom({"share-summary-run-size": {value: "20"}});
    let complete;
    const admission = new Promise(resolve => { complete = resolve; });
    const calls = installFakeFetch((url, options) => {
        if (options.method === "POST") return admission;
        if (url.startsWith("/api/admin/share-summary/runs?")) return {items: [], total: 0, page: 1, totalPages: 0};
        return {id: 1, status: "SUCCESS", pageStatus: "PUBLISHING"};
    });
    state.requests = {};
    state.shareSummaryRuns = {page: 1, items: []};
    state.shareSummarySubmitting = false;
    state.activeShareSummaryRunId = null;
    const posts = () => calls.filter(call => call.options.method === "POST");

    const first = regenerateShareSummary(1);
    await regenerateShareSummary(1);
    assert.equal(posts().length, 1);
    assert.equal(posts()[0].url, "/api/admin/share-summary/runs/1/regenerate");
    const key = posts()[0].options.headers["Idempotency-Key"];
    assert.match(key, /^[0-9a-f-]{36}$/);

    complete({}); await first;
    assert.equal(state.shareSummarySubmitting, false);
    await regenerateShareSummary(1);
    assert.equal(posts().length, 2);
    assert.notEqual(posts()[1].options.headers["Idempotency-Key"], key);
    window.clearTimeout(state.shareSummaryRefreshTimer);
});

test("publish and asset regeneration call their endpoints and surface server errors", async () => {
    const {element} = installFakeDom({"share-summary-run-size": {value: "20"}});
    const calls = installFakeFetch((url, options) => {
        if (options.method === "POST" && url.endsWith("/narration/regenerate")) {
            return {status: 409, body: {message: "分享页正在发布或生成，请稍后再试。"}};
        }
        if (options.method === "POST") return {};
        return {items: [], total: 0, page: 1, totalPages: 0};
    });
    state.requests = {};
    state.shareSummaryRuns = {page: 1, items: []};
    state.activeShareSummaryRunId = null;

    await publishShareSummary(7);
    await regenerateShareSummaryAsset(7, "cover");
    await regenerateShareSummaryAsset(7, "narration");

    assert.deepEqual(calls.filter(call => call.options.method === "POST").map(call => call.url), [
        "/api/admin/share-summary/runs/7/publish",
        "/api/admin/share-summary/runs/7/cover/regenerate",
        "/api/admin/share-summary/runs/7/narration/regenerate"
    ]);
    assert.equal(element("share-summary-history-feedback").textContent, "分享页正在发布或生成，请稍后再试。");
    window.clearTimeout(state.shareSummaryRefreshTimer);
});

test("ParrotBox config form never shows the saved key and keeps it when left blank", () => {
    const {element} = installFakeDom();
    fillParrotBoxConfigForm({baseUrl: "http://192.168.31.75:8080", apiKeyConfigured: true, autoPublish: false, imageStyle: "水彩"});
    assert.equal(element("share-summary-parrotbox-api-key").value, "");
    assert.equal(element("share-summary-parrotbox-api-key").placeholder, "已配置，留空表示不修改");
    assert.equal(element("share-summary-parrotbox-api-key-state").textContent, "已配置");
    assert.equal(element("share-summary-parrotbox-auto-publish").checked, false);
    assert.deepEqual(parrotBoxConfigPayload(), {baseUrl: "http://192.168.31.75:8080", apiKey: "", autoPublish: false, imageStyle: "水彩"});

    fillParrotBoxConfigForm({});
    assert.equal(element("share-summary-parrotbox-api-key-state").textContent, "未配置");
    assert.equal(element("share-summary-parrotbox-auto-publish").checked, true);
    assert.equal(validateParrotBoxConfig({baseUrl: "ftp://nas", imageStyle: ""}), "ParrotBox 地址必须使用 http 或 https。");
    assert.equal(validateParrotBoxConfig({baseUrl: "", imageStyle: "x".repeat(501)}), "封面风格不能超过 500 个字符。");
    assert.equal(validateParrotBoxConfig({baseUrl: "http://192.168.31.75:8080", imageStyle: ""}), "");
});
