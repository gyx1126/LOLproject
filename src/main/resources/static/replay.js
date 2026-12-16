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
