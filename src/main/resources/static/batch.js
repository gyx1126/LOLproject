import { formatPosition } from "./replay-display.js";

export async function runBatch(duration, signal, extract, show) {
    if (!Number.isFinite(duration) || duration <= 0) throw new Error("无法读取录像时长。");
    const total = Math.ceil(Math.min(duration, 900) / 30);
    for (let index = 0; index < total; index++) {
        signal.throwIfAborted();
        const job = await extract(index * 30000);
        signal.throwIfAborted();
        show(job, index + 1, total);
    }
}

export function setupBatch(video, extractFrame) {
    const start = document.querySelector("#batch-start");
    const results = document.querySelector("#batch-results");
    const progress = document.querySelector("#batch-progress");
    const status = document.querySelector("#batch-status");
    let active;
    let replayId;

    function show(job, completed, total) {
        const button = document.createElement("button");
        button.type = "button";
        const image = document.createElement("img");
        image.alt = "";
        image.loading = "lazy";
        image.src = job.resultUrl;
        button.append(image, formatPosition(job.atMs));
        button.addEventListener("click", () => {
            video.pause();
            video.currentTime = job.atMs / 1000;
            video.focus();
        });
        results.append(button);
        progress.textContent = completed + " / " + total;
    }

    video.addEventListener("loadedmetadata", () => {
        start.disabled = Boolean(active) || !Number.isFinite(video.duration);
    });
    start.addEventListener("click", async () => {
        if (active) {
            active.abort();
            return;
        }
        const request = new AbortController();
        active = request;
        start.textContent = "停止批量抽帧";
        results.replaceChildren();
        progress.textContent = "";
        let position;
        try {
            await runBatch(video.duration, request.signal, atMs => {
                position = formatPosition(atMs);
                status.textContent = "正在提取 " + position;
                return extractFrame(replayId, atMs, request.signal, status);
            }, show);
            status.textContent = "已完成，点击缩略图回看原片。";
        } catch (error) {
            if (active !== request) return;
            status.textContent = request.signal.aborted ? "已停止派发，已提交的任务会继续完成。"
                : (position ?? "") + " " + error.message + " 重新开始会复用已完成画面。";
        } finally {
            if (active === request) {
                active = undefined;
                start.textContent = "重新开始";
            }
        }
    });

    return id => {
        active?.abort();
        active = undefined;
        replayId = id;
        start.disabled = true;
        start.textContent = "开始抽帧";
        results.replaceChildren();
        progress.textContent = "";
        status.textContent = "";
    };
}
