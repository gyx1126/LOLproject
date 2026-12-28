import { formatHealth, formatPosition } from "./replay-display.js";

const bands = ["LOW", "MEDIUM", "HIGH"];
const unreadable = sample => !sample.fill && !bands.includes(sample.health);

function drops(before, after) {
    if (before.fill && after.fill && before.fill.width === after.fill.width
        && before.fill.min - after.fill.max >= 3) return true;
    return bands.includes(after.health) && bands.indexOf(before.health) > bands.indexOf(after.health);
}

export async function findDrops(samples, sampleAt, signal) {
    const events = [];
    let uncertain = samples.filter(unreadable).length;
    for (let i = 1; i < samples.length; i++) {
        let before = samples[i - 1];
        const end = samples[i];
        if (!drops(before, end)) continue;
        const count = events.length;
        for (let time = before.atMs + 5000; time <= end.atMs; time += 5000) {
            signal.throwIfAborted();
            const after = time === end.atMs ? end : await sampleAt(time);
            signal.throwIfAborted();
            if (unreadable(after)) uncertain++;
            if (drops(before, after)) events.push({ before, after });
            before = after;
        }
        if (events.length === count) events.push({ before: samples[i - 1], after: end, unresolved: true });
    }
    return { events, uncertain };
}

export async function readHealth(job, signal) {
    const response = await fetch(job.statusUrl + "/observations", { signal });
    if (!response.ok) throw new Error("读取血量失败。");
    const { health, fill } = await response.json();
    return { id: job.id, atMs: job.atMs, health, fill };
}

export function showDrops(container, video, report, reviewCandidate) {
    const summary = document.createElement("p");
    summary.textContent = "血条下降候选 " + report.events.length + " 段，血量未知 " + report.uncertain
        + " 帧。请回看确认英雄和掉血原因。";
    container.replaceChildren(summary);
    for (const { before, after, unresolved } of report.events) {
        const row = document.createElement("div");
        row.className = "row";
        for (const frame of [before, after]) {
            const button = document.createElement("button");
            button.type = "button";
            button.textContent = formatPosition(frame.atMs) + " · " + formatHealth(frame.health, frame.fill);
            button.addEventListener("click", () => {
                video.pause();
                video.currentTime = frame.atMs / 1000;
                video.focus();
            });
            row.append(button);
        }
        row.append(unresolved ? "中间画面不清，具体时间未知" : "原因未知");
        const review = document.createElement("button");
        review.type = "button";
        review.textContent = "生成复盘卡";
        review.addEventListener("click", () => reviewCandidate(before, after, unresolved));
        row.append(review);
        container.append(row);
    }
}
