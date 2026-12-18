const { execFileSync, spawn } = require("node:child_process");
const { existsSync, readFileSync, readdirSync } = require("node:fs");
const { createServer } = require("node:net");
const path = require("node:path");
const { setTimeout: delay } = require("node:timers/promises");

const root = path.resolve(__dirname, "..");
const assets = path.join(root, ".local-tools", "vision-eval");
const args = process.argv.slice(2);
const useCrops = args.includes("--crops");
const frames = path.resolve(args.find((arg) => arg !== "--crops") ?? path.join(root, "data", "validation-2026-12-17"));
const initialSamples = [
    { second: 10, expected: { health: "unknown", wave: "none", camera: "upper_right", gameTime: "00:16" } },
    { second: 149, expected: { health: "high", wave: "both", camera: "upper_left", gameTime: "02:35" } },
    { second: 297, expected: { health: "medium", wave: "both", camera: "upper_left", gameTime: "05:03" } },
];
const labelsFile = args.filter((arg) => arg !== "--crops")[1];
const samples = labelsFile ? readLabels(labelsFile) : initialSamples;

function readLabels(file) {
    const rows = readFileSync(file, "utf8").trim().split(/\r?\n/);
    if (rows.shift() !== "second,health,wave,camera" || rows.length === 0) {
        throw new Error("Expected CSV header: second,health,wave,camera");
    }
    return rows.map((row) => {
        const [second, health, wave, camera] = row.split(",");
        return { second: Number(second), expected: { health, wave, camera } };
    });
}
const fields = {
    health: { type: "string", enum: ["high", "medium", "low", "unknown"] },
    wave: { type: "string", enum: ["both", "blue", "red", "none", "unknown"] },
    camera: { type: "string", enum: ["upper_left", "upper_right", "lower_left", "lower_right", "unknown"] },
    gameTime: { type: "string" },
};
const schema = { type: "object", additionalProperties: false, required: Object.keys(fields), properties: fields };
const prompt = [
    "这是英雄联盟回放的单帧。仅从画面读四项，无法确定填 unknown。",
    "health：左下角选中英雄面板的绿色血条。四分之三以上 high，三分之一以下 low，其余 medium。没有选中英雄面板填 unknown。",
    "wave：主画面能看到红蓝两方小兵填 both，只看到蓝方填 blue，只看到红方填 red，能判断画面内没有小兵填 none。",
    "camera：右下角小地图中，白色矩形视野框中心位于小地图的哪个象限。upper_left、upper_right、lower_left 或 lower_right。",
    "gameTime：画面顶部正中的游戏计时，格式 mm:ss。只输出 JSON，包含 health、wave、camera、gameTime。",
].join("\n");

const crops = [
    ["health 选中英雄面板区域", "crop=iw*0.18:ih*0.15:0:ih*0.76,scale=2*iw:2*ih"],
    ["wave 主画面交战区域", "crop=iw*0.79:ih*0.76:iw*0.10:ih*0.09,scale=640:-2"],
    ["camera 小地图区域", "crop=iw*0.155:ih*0.25:iw*0.845:ih*0.75,scale=3*iw:3*ih"],
    ["gameTime 游戏计时区域", "crop=iw*0.085:ih*0.05:iw*0.46:ih*0.06,scale=3*iw:3*ih"],
];

function imageInput(png) {
    return { type: "image_url", image_url: { url: "data:image/png;base64," + png.toString("base64") } };
}

function modelInput(file) {
    if (!useCrops) {
        return [imageInput(readFileSync(file)), { type: "text", text: prompt }];
    }
    const portableFfmpeg = path.join(root, ".local-tools", "ffmpeg", "ffmpeg.exe");
    const ffmpeg = process.env.REPLAY_FFMPEG || (existsSync(portableFfmpeg) ? portableFfmpeg : "ffmpeg");
    const images = crops.flatMap(([label, filter]) => [
        { type: "text", text: label },
        imageInput(execFileSync(ffmpeg, [
            "-nostdin", "-v", "error", "-i", file, "-vf", filter,
            "-frames:v", "1", "-c:v", "png", "-f", "image2pipe", "pipe:1",
        ], { maxBuffer: 8 * 1024 * 1024, timeout: 15000, windowsHide: true })),
    ]);
    return [...images, { type: "text", text: prompt + "\n四张图各对应其前面的字段标签。" }];
}

async function availablePort() {
    const listener = createServer();
    await new Promise((ready, reject) => {
        listener.once("error", reject);
        listener.listen(0, "127.0.0.1", ready);
    });
    const port = listener.address().port;
    await new Promise((done) => listener.close(done));
    return port;
}

async function waitForModel(url, process) {
    const deadline = performance.now() + 180000;
    while (performance.now() < deadline && process.exitCode === null) {
        try {
            const response = await fetch(url + "/health", { signal: AbortSignal.timeout(2000) });
            if (response.ok) return;
        } catch {}
        await delay(500);
    }
    throw new Error("Local model did not become ready");
}

async function inspectFrame(url, sample) {
    const file = path.join(frames, "frame-" + sample.second + ".png");
    const start = performance.now();
    const content = modelInput(file);
    const response = await fetch(url + "/v1/chat/completions", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        signal: AbortSignal.timeout(120000),
        body: JSON.stringify({
            model: "local-vision",
            temperature: 0,
            max_tokens: 128,
            response_format: { type: "json_schema", schema },
            messages: [{ role: "user", content }],
        }),
    });
    const result = await response.json();
    if (!response.ok) throw new Error("Local model HTTP " + response.status + ": " + (result.error?.message ?? ""));
    const answer = JSON.parse(result.choices[0].message.content);
    const incorrect = Object.keys(sample.expected).filter((field) => answer[field] !== sample.expected[field]);
    return {
        second: sample.second,
        elapsedSeconds: Math.round((performance.now() - start) / 100) / 10,
        completionTokens: result.usage?.completion_tokens,
        expected: sample.expected,
        answer,
        incorrect,
    };
}

async function main() {
    const runtimeDirectory = path.join(assets, "runtime");
    const executable = readdirSync(runtimeDirectory, { recursive: true })
        .find((file) => path.basename(file) === "llama-server.exe");
    if (!executable) throw new Error("llama-server.exe is missing from " + runtimeDirectory);

    const port = await availablePort();
    const url = "http://127.0.0.1:" + port;
    const coldStart = performance.now();
    const server = spawn(path.join(runtimeDirectory, executable), [
        "--model", path.join(assets, "Qwen3VL-2B-Instruct-Q4_K_M.gguf"),
        "--mmproj", path.join(assets, "mmproj-Qwen3VL-2B-Instruct-Q8_0.gguf"),
        "--alias", "local-vision", "--host", "127.0.0.1", "--port", String(port),
        "--ctx-size", "4096", "--threads", "8", "--n-gpu-layers", "0",
        "--no-mmproj-offload", "--parallel", "1", "--offline",
    ], { stdio: ["ignore", "ignore", "pipe"], windowsHide: true });
    let tail = "";
    let spawnError;
    server.on("error", (error) => { spawnError = error; });
    server.stderr.on("data", (data) => { tail = (tail + data.toString()).slice(-2000); });

    try {
        await waitForModel(url, server);
        console.log(JSON.stringify({
            mode: useCrops ? "crops" : "full",
            startupSeconds: Math.round((performance.now() - coldStart) / 100) / 10,
        }));
        let correct = 0;
        for (const sample of samples) {
            const result = await inspectFrame(url, sample);
            console.log(JSON.stringify(result));
            correct += Object.keys(sample.expected).length - result.incorrect.length;
        }
        const total = samples.reduce((count, sample) => count + Object.keys(sample.expected).length, 0);
        console.log(JSON.stringify({ correct, total }));
    } catch (error) {
        if (tail) console.error(tail);
        throw spawnError ?? error;
    } finally {
        server.kill();
    }
}

main().catch((error) => {
    console.error(error.message);
    process.exitCode = 1;
});
