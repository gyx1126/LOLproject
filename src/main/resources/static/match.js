import { followMatch } from "./match-stream.js";
import { formatPosition } from "./replay-display.js";

export function summary(state, progress, message) {
    if (!progress) return message;
    const { sampled, total, unreadable, candidates, segments } = progress;
    if (state === "RUNNING" && !total) return "正在读取血条关键帧…";
    const plan = progress.planned ? `计划细查 ${progress.planned} 段，` : "";
    const mode = progress.adaptive ? `血条初筛 ${sampled}/${total}，加密采样 ${progress.extraSamples} 帧` : `采样 ${sampled}/${total}`;
    const text = `${mode}，血量未知 ${unreadable} 帧，下降候选 ${candidates} 段，${plan}已细查 ${segments.length} 段。`;
    if (state === "RUNNING") return text + (sampled < total ? " 正在扫描…" : " 正在核对证据…");
    if (state !== "DONE") return message + " " + text;
    const remaining = candidates - segments.length;
    if (!candidates) return text + " 未找到可核对的下降，伤害来源未知。";
    return text + (remaining ? ` 另有 ${remaining} 段未细查。` : "");
}

export function setupMatch(video, showReport) {
    const start = document.querySelector("#match-start");
    const status = document.querySelector("#match-status");
    const bar = document.querySelector("#match-bar");
    const list = document.querySelector("#match-segments");
    let id, runId, active, timer, running, stopping;

    function draw(result) {
        const { state, progress, message } = result;
        runId = result.runId;
        const busy = state === "RUNNING" || state === "QUEUED";
        if (running && !busy) document.dispatchEvent(new Event("report-saved"));
        running = busy;
        start.disabled = running && stopping;
        start.textContent = running ? "停止整局复盘" : state === "IDLE" ? "生成整局报告" : "重新生成整局报告";
        status.textContent = running && stopping ? "正在等待当前步骤结束…" : summary(state, progress, message);
        bar.hidden = !running;
        if (progress && progress.sampled < progress.total) {
            bar.max = progress.total;
            bar.value = progress.sampled;
        } else bar.removeAttribute("value");
        list.replaceChildren();
        for (const segment of progress?.segments ?? []) {
            const row = document.createElement("article");
            const jump = document.createElement("button");
            jump.type = "button";
            jump.textContent = formatPosition(segment.jumpMs) + " · " + segment.cause;
            jump.onclick = () => {
                video.pause();
                video.currentTime = segment.jumpMs / 1000;
                video.focus();
            };
            row.append(jump);
            if (segment.reportId) {
                const detail = document.createElement("button");
                detail.type = "button";
                detail.textContent = "查看片段报告";
                detail.onclick = () => showReport(segment.reportId);
                row.append(detail);
            }
            const note = document.createElement("p");
            note.textContent = formatPosition(segment.startMs) + " – " + formatPosition(segment.endMs) + " · " + segment.detail;
            row.append(note);
            list.append(row);
        }
    }

    let unsubscribe;
    globalThis.addEventListener?.("pagehide", () => {
        unsubscribe?.();
        clearTimeout(timer);
        active?.abort();
        active = null;
    });
    globalThis.addEventListener?.("pageshow", event => {
        if (event.persisted && id) request("GET");
    });

    async function request(method, poll = false) {
        unsubscribe?.();
        clearTimeout(timer);
        active?.abort();
        const controller = active = new AbortController();
        const params = new URLSearchParams();
        if (method !== "POST" && runId) params.set("runId", runId);
        if (method === "POST") {
            for (const field of document.querySelectorAll("#case-context [name]"))
                if (field.name !== "lane") params.set(field.name, field.value);
            params.set("focus", document.querySelector("#knowledge-focus").value);
        }
        try {
            const response = await fetch("/api/replays/" + id + "/match-review?" + params,
                { method, cache: "no-store", signal: controller.signal });
            if (active !== controller) return;
            if (!response.ok) throw Error(response.status === 429 ? "整局复盘繁忙，请在 5 秒后重试。" : "请求未完成，请检查录像或服务。");
            const result = await response.json();
            if (active !== controller || result.replayId !== id) return;
            draw(result);
            if (running && runId && !poll && globalThis.EventSource &&
                    new URLSearchParams(globalThis.location?.search).get("progress") !== "poll") {
                unsubscribe = followMatch(id, runId, draw, () => request("GET", true));
            } else if (running) timer = setTimeout(() => request("GET", true), 1500);
        } catch (error) {
            if (controller !== active) return;
            status.textContent = error.message;
            stopping = false;
            start.disabled = false;
            if (running || method === "GET") timer = setTimeout(() => request("GET", poll), 3000);
        }
    }

    start.onclick = () => {
        start.disabled = true;
        stopping = running;
        request(running ? "DELETE" : "POST");
    };
    return replayId => {
        id = replayId;
        running = stopping = false;
        draw({ state: "IDLE", message: "" });
        start.disabled = true;
        request("GET");
    };
}
