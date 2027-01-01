import { setupMatch } from './match.js';
import { setupKnowledgeImport } from "./knowledge.js";
import { setupAutoReview } from './auto-review.js';
import { setupLibrary } from "./library.js";
import { setupReports } from "./reports.js";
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
const resetAuto = setupAutoReview(video);
const resetBatch = setupBatch(video, extractFrame, tradeReview.reviewCandidate);
let replayId;
let frameRequest;
let frameUrl;

const refreshLibrary = setupLibrary((item, atMs) => {
    showReplay(item, atMs);
    playback.scrollIntoView({ block: "start" });
});

let pendingTime;
let loadPreview;
const showReport = setupReports((item, atMs) => {
    showReplay(item, atMs, false);
    playback.scrollIntoView({ block: "start" });
});

const resetMatch = setupMatch(video, showReport);

function showReplay(item, atMs, preview = true) {
    loadPreview = preview;
    seekButton.disabled = true;
    seekStatus.textContent = "";
    timestamp.value = "";
    frameRequest?.abort();
    frameRequest = undefined;
    clearFrame();
    frameStatus.textContent = "";
    frameButton.disabled = true;
    replayId = item.id;
    pendingTime = atMs;
    tradeReview.reset(replayId);
    resetBatch(replayId);
    resetAuto(replayId);
    resetMatch(replayId);
    playback.hidden = false;
    document.querySelector("#playback-heading").textContent = "回看录像 · " + item.name;
    video.src = item.videoUrl ?? `/api/replays/${item.id}/video`;
}

function upload(file, prefix) {
    return new Promise((resolve, reject) => {
        const body = new FormData();
        body.append("video", file);
        const request = new XMLHttpRequest();
        request.open("POST", "/api/replays");
        request.responseType = "json";
        request.upload.onprogress = event => {
            if (event.lengthComputable) progress.value = event.loaded / event.total * 100;
        };
        request.upload.onload = () => { importStatus.textContent = prefix + " 正在核对并保存…"; };
        request.onload = () => {
            if ([200, 201].includes(request.status) && request.response?.videoUrl) resolve(request.response);
            else reject(new Error(request.response?.detail ?? "导入失败，请重试。"));
        };
        request.onerror = () => reject(new Error("无法连接本地服务，请确认应用仍在运行。"));
        request.send(body);
    });
}

importForm.addEventListener("submit", async event => {
    event.preventDefault();
    const files = [...fileInput.files];
    if (!files.length || importButton.disabled) return;
    fileInput.disabled = importButton.disabled = true;
    progress.hidden = false;
    let added = 0, duplicates = 0, last;
    const errors = [];
    try {
        for (const [index, file] of files.entries()) {
            const prefix = `[${index + 1}/${files.length}] ${file.name}`;
            progress.value = 0;
            importStatus.textContent = prefix + " 正在导入…";
            try {
                if (!/\.mp4$/i.test(file.name) || !file.size) throw new Error("请选择非空 MP4。");
                if (file.size > 4 * 1024 ** 3) throw new Error("录像大小超过 4 GB。");
                const result = await upload(file, prefix);
                if (result.duplicate) duplicates++;
                else added++;
                last = { ...result, name: file.name };
            } catch (error) {
                errors.push(file.name + " " + error.message);
            }
        }
        importStatus.textContent = [`新增 ${added} 段，重复复用 ${duplicates} 段。`, ...errors].join(" ");
        if (last) {
            showReplay(last);
            refreshLibrary(true);
        }
    } finally {
        fileInput.disabled = importButton.disabled = false;
        progress.hidden = true;
    }
});

video.addEventListener("loadedmetadata", () => {
    seekButton.disabled = false;
    if (pendingTime !== undefined) {
        const atMs = pendingTime;
        pendingTime = undefined;
        video.currentTime = atMs / 1000;
        if (loadPreview) previewFrame(atMs);
        else seekStatus.textContent = `报告回看 · ${formatPosition(atMs)}`;
    }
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

frameButton.addEventListener("click", () => previewFrame(Math.round(video.currentTime * 1000)));

async function previewFrame(atMs) {
    video.pause();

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
}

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
    refreshLibrary();
    while (job.state === "QUEUED" || job.state === "RUNNING") {
        signal.throwIfAborted();
        status.textContent = job.state === "QUEUED"
            ? `录像 ${position} 的任务正在排队…`
            : `正在后台提取 ${position} 的画面…`;
        await new Promise((next) => setTimeout(next, 500));
        response = await waitForFrameService(job.statusUrl, signal, status);
        job = await response.json();
    }
    refreshLibrary();
    if (job.state !== "SUCCEEDED") throw new Error(job.error ?? "抽帧失败，请重试。");
    signal.throwIfAborted();
    return job;
}


setupKnowledgeImport(document.querySelector("#knowledge-reload"), document.querySelector("#knowledge-message"));
