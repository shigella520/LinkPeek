// ParrotBox connection settings: address, write-only API key, auto publish and cover style.
import {fetchJson} from "../../core/api.js";
import {state} from "../../core/state.js";
import {closeModal, openModal, setFeedback} from "../../core/ui.js";

const FEEDBACK = "share-summary-parrotbox-config-modal-feedback";

export async function loadParrotBoxConfig() {
    state.parrotBoxConfig = await fetchJson("/api/admin/share-summary/parrotbox-config");
    return state.parrotBoxConfig;
}

export async function openParrotBoxConfigModal() {
    openModal("share-summary-parrotbox-config-modal");
    resetParrotBoxTestButton();
    setFeedback(FEEDBACK, "正在读取 ParrotBox 配置...", "");
    try {
        fillParrotBoxConfigForm(await loadParrotBoxConfig());
        setFeedback(FEEDBACK, "", "");
    } catch (error) {
        setFeedback(FEEDBACK, error.message, "is-error");
    }
}

export function closeParrotBoxConfigModal(clearFeedback = true) {
    closeModal("share-summary-parrotbox-config-modal");
    document.getElementById("share-summary-parrotbox-config-form").reset();
    resetParrotBoxTestButton();
    if (clearFeedback) {
        setFeedback(FEEDBACK, "", "");
    }
}

export function fillParrotBoxConfigForm(config = {}) {
    document.getElementById("share-summary-parrotbox-auto-publish").checked = config.autoPublish !== false;
    document.getElementById("share-summary-parrotbox-base-url").value = config.baseUrl || "";
    const key = document.getElementById("share-summary-parrotbox-api-key");
    key.value = "";
    key.placeholder = config.apiKeyConfigured ? "已配置，留空表示不修改" : "在 ParrotBox 后台创建的接入密钥";
    const keyState = document.getElementById("share-summary-parrotbox-api-key-state");
    keyState.textContent = config.apiKeyConfigured ? "已配置" : "未配置";
    keyState.className = `status-pill ${config.apiKeyConfigured ? "is-success" : ""}`.trim();
    document.getElementById("share-summary-parrotbox-image-style").value = config.imageStyle || "";
}

export function parrotBoxConfigPayload() {
    return {
        baseUrl: document.getElementById("share-summary-parrotbox-base-url").value.trim(),
        apiKey: document.getElementById("share-summary-parrotbox-api-key").value.trim(),
        autoPublish: document.getElementById("share-summary-parrotbox-auto-publish").checked,
        imageStyle: document.getElementById("share-summary-parrotbox-image-style").value.trim()
    };
}

export function validateParrotBoxConfig(payload) {
    if (payload.baseUrl) {
        try {
            const url = new URL(payload.baseUrl);
            if (url.protocol !== "http:" && url.protocol !== "https:") {
                return "ParrotBox 地址必须使用 http 或 https。";
            }
        } catch (error) {
            return "ParrotBox 地址必须是合法 URL。";
        }
    }
    if (payload.imageStyle.length > 500) {
        return "封面风格不能超过 500 个字符。";
    }
    return "";
}

export async function saveParrotBoxConfig(event) {
    event.preventDefault();
    const payload = parrotBoxConfigPayload();
    const error = validateParrotBoxConfig(payload);
    if (error) {
        setFeedback(FEEDBACK, error, "is-error");
        return;
    }
    setFeedback(FEEDBACK, "正在保存 ParrotBox 配置...", "");
    try {
        state.parrotBoxConfig = await fetchJson("/api/admin/share-summary/parrotbox-config", {
            method: "PUT",
            body: JSON.stringify(payload)
        });
        fillParrotBoxConfigForm(state.parrotBoxConfig);
        setFeedback(FEEDBACK, state.parrotBoxConfig.configured
            ? "ParrotBox 配置已保存。"
            : "已保存。填写地址和 API Key 后才能发布分享页。", "is-success");
    } catch (saveError) {
        setFeedback(FEEDBACK, saveError.message, "is-error");
    }
}

// Tests the form values; blank fields fall back to the saved address or key on the server.
export async function testParrotBoxConfig() {
    const button = document.getElementById("share-summary-parrotbox-config-test-button");
    const payload = parrotBoxConfigPayload();
    const error = validateParrotBoxConfig(payload);
    resetParrotBoxTestButton();
    if (error) {
        setFeedback(FEEDBACK, error, "is-error");
        button.classList.add("is-error");
        return;
    }
    button.disabled = true;
    button.textContent = "测试中";
    setFeedback(FEEDBACK, "正在连接 ParrotBox...", "");
    try {
        const result = await fetchJson("/api/admin/share-summary/parrotbox-config/test", {
            method: "POST",
            body: JSON.stringify(payload)
        });
        button.classList.toggle("is-success", Boolean(result.success));
        button.classList.toggle("is-error", !result.success);
        setFeedback(FEEDBACK, result.success
            ? `连接成功，耗时 ${result.durationMs} ms。`
            : `连接失败：${result.message || "未知错误"}`, result.success ? "is-success" : "is-error");
    } catch (testError) {
        button.classList.add("is-error");
        setFeedback(FEEDBACK, testError.message, "is-error");
    } finally {
        button.disabled = false;
        button.textContent = "测试连接";
    }
}

function resetParrotBoxTestButton() {
    const button = document.getElementById("share-summary-parrotbox-config-test-button");
    button.disabled = false;
    button.textContent = "测试连接";
    button.classList.remove("is-success", "is-error");
}
