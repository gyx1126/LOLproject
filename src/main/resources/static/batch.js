import { formatPosition } from "./replay-display.js";
import { findDrops, readHealth, showDrops } from "./health-drops.js";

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

export function setupBatch(video, extractFrame, reviewCandidate) {
    const start = document.querySelector("#batch-start");
    const results = document.querySelector("#batch-results");
    const progress = document.querySelector("#batch-progress");
    const status = document.querySelector("#batch-status");
    const scan = document.querySelector("#scan-drops");
    const drops = document.querySelector("#drop-results");
    const jobs = [];
    let analysis;

    function clearAnalysis() {
        analysis?.abort();
        analysis = undefined;
        jobs.length = 0;
        drops.replaceChildren();
        scan.disabled = true;
        scan.textContent = "查找掉血片段";
    }

    scan.addEventListener("click", async () => {
        if (analysis) {
            analysis.abort();
            return;
        }
        const request = new AbortController();
        const { signal } = request;
        analysis = request;
        scan.textContent = "停止查找";
        try {
            const samples = [];
            for (const job of jobs) {
                signal.throwIfAborted();
                drops.textContent = "读取血量 " + (samples.length + 1) + " / " + jobs.length;
                samples.push(await readHealth(job, signal));
            }
            const report = await findDrops(samples, async atMs => {
                const job = await extractFrame(replayId, atMs, signal, drops);
                return readHealth(job, signal);
            }, signal);
            if (analysis === request) showDrops(drops, video, report, reviewCandidate);
        } catch (error) {
            if (analysis === request) {
                drops.textContent = signal.aborted ? "已停止查找。" : error.message + " 请重新查找。";
            }
        } finally {
            if (analysis === request) {
                analysis = undefined;
                scan.textContent = "查找掉血片段";
            }
        }
    });
    let active;
    let replayId;

    function show(job, completed, total) {
        jobs.push(job);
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
        clearAnalysis();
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
            scan.disabled = jobs.length < 2;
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
        clearAnalysis();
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
