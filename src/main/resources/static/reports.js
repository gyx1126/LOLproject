import { element, button, row, pages } from "./library.js";
import { renderKnowledge } from './knowledge.js';
import { formatHealth, formatPosition } from "./replay-display.js";

export function reportQuery({ hero, opponent, cause, start, end }) {
    const params = new URLSearchParams();
    if (hero.trim()) params.set("hero", hero.trim());
    if (opponent.trim()) params.set("opponent", opponent.trim());
    if (cause) params.set("cause", cause);
    if (start && end && start > end) throw new Error("开始日期不能晚于结束日期。");
    if (start) params.set("from", new Date(start + "T00:00:00").getTime());
    if (end) {
        const until = new Date(end + "T00:00:00");
        until.setDate(until.getDate() + 1);
        params.set("until", until.getTime());
    }
    return params.toString();
}

function matchup(r) {
    return (r.hero || "未填英雄") + " 对 " + (r.opponent || "未填对手");
}

function interval(r) {
    return formatPosition(r.startMs) + " – " + formatPosition(r.endMs);
}

export function setupReports(open) {
    const form = document.getElementById("report-filter");
    const dialog = document.getElementById("report-dialog");
    const detail = document.getElementById("report-detail");
    const list = pages("report", 5, r => row(matchup(r), [new Date(r.createdAt).toLocaleString("zh-CN"),
        r.cause + " · " + interval(r)], [button("查看报告", () => show(r.id))]));
    let request;

    function filter() {
        try {
            const query = reportQuery(Object.fromEntries(new FormData(form)));
            list.load("/api/reports" + (query ? "?" + query : ""), 1);
        } catch (error) {
            list.stop();
            document.getElementById("report-message").textContent = error.message;
        }
    }

    async function show(id) {
        const current = request = new AbortController();
        detail.textContent = "正在读取报告…";
        dialog.showModal();
        try {
            const response = await fetch("/api/reports/" + id, { signal: current.signal });
            if (!response.ok) throw new Error();
            const { summary: r, snapshot } = await response.json();
            if (current.signal.aborted) return;
            const { damage, context, trade } = snapshot;
            const origin = damage.origin === "MODEL" ? "本地模型" : "画面规则";
            const links = element("div", "", "row");
            const jump = (label, time) => button(label + " " + formatPosition(time), () => {
                dialog.close();
                open({ id: r.replayId, name: matchup(r) }, time);
            });
            links.append(jump("换血前", r.startMs), jump("换血后", r.endMs));
            if (Number.isSafeInteger(damage.contactMs)) links.prepend(jump("疑似命中", damage.contactMs));
            detail.replaceChildren(element("h3", matchup(r)), element("p", [new Date(r.createdAt).toLocaleString("zh-CN"),
                context.patch, context.lane].filter(Boolean).join(" · ")),
                element("h3", damage.cause + " · " + origin), element("p", damage.detail),
                element("p", trade.hint), element("h3", "回看原片"), links);
            if (damage.times.length) {
                const samples = element("div", "", "row");
                damage.times.forEach((time, i) => {
                    const link = jump(formatHealth(damage.health[i], damage.fills[i]), time);
                    link.className = "secondary";
                    samples.append(link);
                });
                detail.append(element("h3", "血量证据"), samples);
            }
            renderKnowledge(detail, snapshot.advice);
            if (!snapshot.advice && trade.example) detail.append(element("h3", "高手对照"),
                element("p", trade.example.timestamp + " · " + trade.example.action));
        } catch {
            if (!current.signal.aborted) detail.textContent = "读取报告失败，请关闭后重试。";
        }
    }

    dialog.onclose = () => request?.abort();
    document.getElementById("report-close").onclick = () => dialog.close();
    form.onsubmit = e => { e.preventDefault(); filter(); };
    document.getElementById("report-clear").onclick = () => { form.reset(); filter(); };
    document.getElementById("report-refresh").onclick = filter;
    document.addEventListener("report-saved", filter);
    filter();
    return show;
}
