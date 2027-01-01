import { renderKnowledge } from './knowledge.js';
import { formatHealth, formatPosition } from "./replay-display.js";

export function setupAutoReview(video) {
    const button = document.querySelector("#auto-review");
    const status = document.querySelector("#auto-status");
    const evidence = document.querySelector("#auto-evidence");
    const trace = document.querySelector("#auto-trace");
    const history = document.querySelector("#auto-history");
    let replayId;
    let active;

    function clear() {
        document.querySelector("#auto-knowledge").replaceChildren();
        trace.hidden = true;
        history.replaceChildren();
        evidence.replaceChildren();
        status.textContent = "";
    }

    function jump(container, ms, label) {
        const link = document.createElement("button");
        link.type = "button";
        link.textContent = formatPosition(ms) + " · " + label;
        link.addEventListener("click", () => {
            video.pause();
            video.currentTime = ms / 1000;
            video.focus();
        });
        container.append(link);
    }

    video.addEventListener("loadedmetadata", () => { button.disabled = !replayId || !!active; });
    video.addEventListener("error", () => { button.disabled = true; });
    button.addEventListener("click", async () => {
        video.pause();
        clear();
        const startMs = Math.round(video.currentTime * 1000);
        const params = new URLSearchParams({ startMs });
        for (const field of document.querySelectorAll("#case-context [name]"))
            params.set(field.name, field.value);
        const focus = document.querySelector("#knowledge-focus").value?.trim();
        if (focus) params.set("focus", focus);
        const request = new AbortController();
        active = request;
        button.disabled = true;
        status.textContent = "正在从 " + formatPosition(startMs) + " 抽帧、核对血条和伤害证据…";
        try {
            const response = await fetch("/api/replays/" + replayId + "/auto-review?" + params,
                { method: "POST", signal: request.signal });
            const result = await response.json();
            if (active !== request) return;
            if (!response.ok) {
                status.textContent = "未知。" + (result.detail || "复盘未完成，请重试。");
                return;
            }
            const { damage, samples, reportId } = result;
            status.textContent = damage.cause + "。" + damage.detail + (reportId ? " 已保存到复盘报告。" : " 本次未保存。");
            if (Number.isSafeInteger(damage.contactMs)) jump(evidence, damage.contactMs, "疑似命中");
            for (const { atMs, observation } of samples)
                jump(evidence, atMs, formatHealth(observation.health, observation.fill));
            document.querySelector("#auto-steps").textContent = result.steps.join(" → ");
            history.textContent = result.history.length ? "本局历史（仅供对照）" : "本局暂无历史报告。";
            for (const item of result.history) jump(history, item.startMs, item.cause);
            renderKnowledge(document.querySelector("#auto-knowledge"), result.advice);
            trace.hidden = false;
            if (reportId) document.dispatchEvent(new Event("report-saved"));
        } catch {
            if (active === request) status.textContent = "未知。无法确认复盘结果，请检查本地服务和历史报告。";
        } finally {
            if (active === request) {
                active = undefined;
                button.disabled = !!video.error;
            }
        }
    });
    return id => {
        active?.abort();
        active = undefined;
        replayId = id;
        button.disabled = true;
        clear();
    };
}
