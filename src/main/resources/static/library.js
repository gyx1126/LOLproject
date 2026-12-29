import { formatPosition } from "./replay-display.js";

export function taskSummary({ queued, running, succeeded, failed }) {
    const total = queued + running + succeeded + failed;
    if (!total) return "暂无抽帧任务";
    return [`抽帧成功 ${succeeded}/${total}`, queued && `排队 ${queued}`,
        running && `处理中 ${running}`, failed && `失败 ${failed}`].filter(Boolean).join(" · ");
}

export function describe(item) {
    const size = item.bytes < 1048576 ? Math.ceil(item.bytes / 1024) + " KB"
        : (item.bytes / 1048576).toFixed(1) + " MB";
    const duration = item.durationMs > 0 ? formatPosition(item.durationMs).split(".")[0] : "时长未知";
    const dimensions = item.width && item.height ? item.width + " × " + item.height : "分辨率未知";
    return [new Date(item.importedAt).toLocaleString("zh-CN"), duration, dimensions, size].join(" · ");
}

function element(tag, text = "", style = "") {
    const el = document.createElement(tag);
    el.className = style;
    el.textContent = text;
    return el;
}

function button(label, action, disabled = false, secondary = false) {
    const el = element("button", label, secondary ? "secondary" : "");
    el.type = "button";
    el.disabled = disabled;
    el.addEventListener("click", action);
    return el;
}

function row(title, lines, actions) {
    const container = element("div", "", "library-item row");
    const info = element("div");
    info.append(element("strong", title), ...lines.filter(Boolean).map(line => element("p", line)));
    const controls = element("div", "", "row");
    controls.append(...actions);
    container.append(info, controls);
    return container;
}

const byId = id => document.getElementById(id);

// A later page request or a closed dialog must supersede any in-flight response.
export { element, button, row };

export function pages(prefix, size, render, active = () => false) {
    let request, timer, base, page = 1;
    const items = byId(prefix + "-items");
    const nav = byId(prefix + "-pages");
    const message = byId(prefix + "-message");
    function stop() {
        request?.abort();
        clearTimeout(timer);
    }
    async function load(url = base, number = page) {
        stop();
        const current = request = new AbortController();
        if (url !== base || number !== page) {
            items.replaceChildren();
            nav.replaceChildren();
        }
        base = url;
        page = number;
        try {
            const separator = base.includes("?") ? "&" : "?";
            const response = await fetch(`${base}${separator}page=${page}&size=${size}`, { signal: current.signal });
            if (!response.ok) throw new Error();
            const data = await response.json();
            if (current.signal.aborted) return;
            const last = Math.ceil(data.total / size);
            if (prefix === "history") byId("history-count").textContent = data.total + " 段";
            if (prefix === "report") byId("report-count").textContent = data.total + " 份";
            const empty = { history: "还没有录像，导入后可从这里继续回看。", task: "还没有抽帧任务。",
                report: "没有匹配的报告。生成换血复盘后点击「本地分析掉血原因并保存报告」。" };
            message.textContent = data.total ? "" : empty[prefix];
            items.replaceChildren(...data.items.map(render));
            nav.replaceChildren();
            if (last > 1) nav.append(button("上一页", () => load(base, page - 1), page <= 1),
                element("span", `${page} / ${last}`), button("下一页", () => load(base, page + 1), page >= last));
            if (data.items.some(active)) timer = setTimeout(() => load(), 1500);
        } catch {
            if (!current.signal.aborted) message.textContent = "读取失败，请刷新或重新打开。";
        }
    }
    return { load, stop };
}

export function queueSummary({ queued, delayed, running, failed, capacity }) {
    return [`在途 ${queued + running}/${capacity}`, `排队 ${queued}（含等待重试 ${delayed}）`,
        `处理中 ${running}`, `失败 ${failed}`, failed > 20 && "仅列出最近排队的 20 项",
        queued + running >= capacity && "队列已满，请稍后提交"].filter(Boolean).join(" · ");
}

function setupQueue(refreshHistory) {
    const panel = byId("queue-panel");
    const message = byId("queue-message");
    const list = byId("queue-failed");
    let timer, version = 0;
    async function refresh() {
        clearTimeout(timer);
        const current = ++version;
        if (!panel.open) return;
        try {
            const response = await fetch("/api/frame-jobs/queue");
            if (!response.ok) throw new Error();
            const data = await response.json();
            if (current !== version) return;
            message.textContent = queueSummary(data);
            list.replaceChildren(...data.deadLetters.map(job => row(
                `录像 ${job.replayId.slice(0, 8)} · ${formatPosition(job.atMs)}`,
                [job.error, job.attempts && `已领取 ${job.attempts} 次`], [
                    button("重试", async event => {
                        const control = event.currentTarget;
                        control.disabled = true;
                        try {
                            const result = await fetch(`/api/replays/${job.replayId}/frame-jobs?atMs=${job.atMs}`, { method: "POST" });
                            if (!result.ok) throw new Error();
                            refreshHistory();
                            refresh();
                        } catch {
                            message.textContent = "重试失败，请检查录像是否存在或队列是否已满。";
                            control.disabled = false;
                        }
                    }, data.queued + data.running >= data.capacity)
                ])));
            if (data.queued + data.running) timer = setTimeout(refresh, 2000);
        } catch {
            if (current === version) message.textContent = "队列读取失败，请点击刷新。";
        }
    }
    panel.ontoggle = refresh;
    return refresh;
}

export function setupLibrary(open) {
    const dialog = byId("task-dialog");
    const state = { QUEUED: "排队中", RUNNING: "处理中", FAILED: "失败", SUCCEEDED: "已完成" };
    let selected;
    async function retry(job, control) {
        control.disabled = true;
        const id = selected.id;
        try {
            const response = await fetch(`/api/replays/${id}/frame-jobs?atMs=${job.atMs}`, { method: "POST" });
            if (!response.ok) throw new Error();
            if (dialog.open && selected.id === id) tasks.load();
            history.load();
        } catch {
            if (selected.id === id) byId("task-message").textContent = "重试失败，请检查队列或重新打开。";
            control.disabled = false;
        }
    }
    const tasks = pages("task", 6, job => {
        const actions = [];
        if (job.state === "FAILED") actions.push(button("重试", e => retry(job, e.currentTarget)));
        if (job.state === "SUCCEEDED") actions.push(button("查看画面", () => {
            dialog.close();
            open(selected, job.atMs);
        }));
        return row(formatPosition(job.atMs), [state[job.state], job.error], actions);
    }, job => ["QUEUED", "RUNNING"].includes(job.state));
    const history = pages("history", 5, item => row(item.name, [describe(item), taskSummary(item),
        !item.available && "本地文件缺失，请重新导入原片。"], [
        button("任务", () => {
            selected = item;
            byId("task-name").textContent = item.name;
            dialog.showModal();
            tasks.load(`/api/replays/${item.id}/frame-jobs`, 1);
        }, !item.available, true),
        button("回看", () => open(item), !item.available)
    ]), item => item.running + item.queued > 0);
    byId("task-close").onclick = () => dialog.close();
    dialog.onclose = () => { tasks.stop(); history.load(); };
    const refreshQueue = setupQueue(() => history.load());
    byId("history-refresh").onclick = () => { refreshQueue(); history.load(); };
    history.load("/api/replays", 1);
    return (first = false) => {
        refreshQueue();
        return first ? history.load("/api/replays", 1) : history.load();
    };
}
