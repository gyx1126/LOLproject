import { setupBatch } from "./batch.js";
import { formatPosition, showObservation } from "./replay-display.js";
import { createTradeReview } from "./trade-review.js";

const importForm = document.querySelector("#import-form");
const fileInput = document.querySelector("#video-file");
const importButton = document.querySelector("#import-button");
const progress = document.querySelector("#upload-progress");
const importStatus = document.querySelector("#import-status");
const playback = document.querySelector("#playback");
const video = document.querySelector("#video");
const seekForm = document.querySelector("#seek-form");
const timestamp = document.querySelector("#timestamp");
const seekButton = document.querySelector("#seek-button");
const seekStatus = document.querySelector("#seek-status");
const frameButton = document.querySelector("#frame-button");
const frameStatus = document.querySelector("#frame-status");
const framePreview = document.querySelector("#frame-preview");
const observations = document.querySelector("#frame-observations");
const tradeReview = createTradeReview((atMs) => {
    video.pause();
    video.currentTime = atMs / 1000;
    video.focus();
    seekStatus.textContent = `已跳转到 ${formatPosition(atMs)}。`;
});
const resetBatch = setupBatch(video, extractFrame, tradeReview.reviewCandidate);
let replayId;
let frameRequest;
let frameUrl;

importForm.addEventListener("submit", (event) => {
    event.preventDefault();
    const file = fileInput.files[0];
    if (!file || !/\.mp4$/i.test(file.name) || !file.size) {
        importStatus.textContent = "请选择一个非空的 MP4 录像。";
        return;
    }
    if (file.size > 4 * 1024 ** 3) {
        importStatus.textContent = "录像大小超过 4 GB。";
        return;
    }

    const body = new FormData();
    body.append("video", file);
    const request = new XMLHttpRequest();
    request.open("POST", "/api/replays");
    request.responseType = "json";
    request.upload.addEventListener("progress", (event) => {
        if (event.lengthComputable) {
            progress.value = (event.loaded / event.total) * 100;
        }
    });
    request.upload.addEventListener("load", () => {
        importStatus.textContent = "正在保存录像…";
    });
    request.addEventListener("load", () => {
        if (request.status !== 201 || !request.response?.videoUrl) {
            importStatus.textContent = request.response?.detail ?? "导入失败，请重试。";
            return;
        }
        importStatus.textContent = `已导入 ${file.name}。`;
        seekButton.disabled = true;
        seekStatus.textContent = "";
        frameRequest?.abort();
        frameRequest = undefined;
        clearFrame();
        frameStatus.textContent = "";
        frameButton.disabled = true;
        replayId = request.response.id;
        tradeReview.reset(replayId);
        resetBatch(replayId);
        playback.hidden = false;
        video.src = request.response.videoUrl;
    });
    request.addEventListener("error", () => {
        importStatus.textContent = "无法连接本地服务，请确认应用仍在运行。";
    });
    request.addEventListener("loadend", () => {
        fileInput.disabled = false;
        importButton.disabled = false;
        progress.hidden = true;
    });

    fileInput.disabled = true;
    importButton.disabled = true;
    progress.removeAttribute("value");
    progress.hidden = false;
    importStatus.textContent = "正在导入录像…";
    request.send(body);
});

video.addEventListener("loadedmetadata", () => {
    seekButton.disabled = false;
});

video.addEventListener("error", () => {
    seekButton.disabled = true;
    seekStatus.textContent = "浏览器无法播放该录像。请尝试使用 H.264 编码的 MP4。";
});

for (const event of ["loadeddata", "seeking", "seeked", "emptied", "error"]) {
    video.addEventListener(event, updateFrameButton);
}

seekForm.addEventListener("submit", (event) => {
    event.preventDefault();
    if (seekButton.disabled) {
        return;
    }
    const value = timestamp.value.trim();
    const match = /^(\d{1,4}):([0-5]\d)$/.exec(value);
    if (!match) {
        seekStatus.textContent = "请输入类似 05:40 的录像时间。";
        return;
    }
    const seconds = Number(match[1]) * 60 + Number(match[2]);
    if (seconds > video.duration) {
        seekStatus.textContent = "这个时间超出了录像长度。";
        return;
    }
    video.currentTime = seconds;
    seekStatus.textContent = `已跳转到 ${value}。`;
});

frameButton.addEventListener("click", async () => {
    video.pause();
    const atMs = Math.round(video.currentTime * 1000);
    const position = formatPosition(atMs);
    const request = new AbortController();
    frameRequest = request;
    updateFrameButton();
    clearFrame();
    frameStatus.textContent = `正在提交 ${position} 的抽帧任务…`;
    try {
        const job = await extractFrame(replayId, atMs, request.signal, frameStatus);
        const response = await waitForFrameService(job.resultUrl, request.signal);
        const png = await response.blob();
        if (frameRequest !== request) return;
        frameUrl = URL.createObjectURL(png);
        framePreview.src = frameUrl;
        framePreview.hidden = false;
        frameStatus.textContent = `录像 ${position}`;
        tradeReview.setFrame(job);
        await showObservations(job.statusUrl, request);
    } catch (error) {
        if (frameRequest === request) frameStatus.textContent = error.message;
    } finally {
        if (frameRequest === request) {
            frameRequest = undefined;
            updateFrameButton();
        }
    }
});

async function showObservations(statusUrl, request) {
    let observed = {};
    try {
        const response = await frameFetch(`${statusUrl}/observations`, { signal: request.signal });
        observed = await response.json();
    } catch {
        // The preview remains usable when observation data is unavailable.
    }
    if (frameRequest !== request) return;
    showObservation(observations, observed);
    observations.hidden = false;
}

async function frameFetch(url, options) {
    const response = await fetch(url, options);
    if (!response.ok) {
        const error = await response.json().catch(() => null);
        throw new Error(error?.detail ?? "抽帧失败，请重试。");
    }
    return response;
}

async function waitForFrameService(url, signal, status = frameStatus) {
    const deadline = performance.now() + 30000;
    while (true) {
        try {
            return await frameFetch(url, { signal });
        } catch (error) {
            signal.throwIfAborted();
            if (!(error instanceof TypeError)) throw error;
            if (performance.now() >= deadline) {
                throw new Error("本地服务暂未恢复，请启动服务后重新查询画面。");
            }
            status.textContent = "正在等待本地服务恢复…";
            await new Promise((next) => setTimeout(next, 1000));
        }
    }
}

function updateFrameButton() {
    frameButton.disabled = !replayId || video.readyState < HTMLMediaElement.HAVE_CURRENT_DATA
        || video.seeking || Boolean(video.error) || Boolean(frameRequest);
}

function clearFrame() {
    tradeReview.setFrame(undefined);
    observations.hidden = true;
    framePreview.hidden = true;
    framePreview.removeAttribute("src");
    if (frameUrl) URL.revokeObjectURL(frameUrl);
    frameUrl = undefined;
}

async function extractFrame(replayId, atMs, signal, status) {
    const position = formatPosition(atMs);
    let response = await frameFetch(`/api/replays/${encodeURIComponent(replayId)}/frame-jobs?atMs=${atMs}`, {
        method: "POST",
        signal: signal,
    });
    let job = await response.json();
    while (job.state === "QUEUED" || job.state === "RUNNING") {
        signal.throwIfAborted();
        status.textContent = job.state === "QUEUED"
            ? `录像 ${position} 的任务正在排队…`
            : `正在后台提取 ${position} 的画面…`;
        await new Promise((next) => setTimeout(next, 500));
        response = await waitForFrameService(job.statusUrl, signal, status);
        job = await response.json();
    }
    if (job.state !== "SUCCEEDED") throw new Error(job.error ?? "抽帧失败，请重试。");
    signal.throwIfAborted();
    return job;
}
