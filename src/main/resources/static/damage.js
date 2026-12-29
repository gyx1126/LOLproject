import { formatHealth, formatPosition } from "./replay-display.js";

export function setupDamage(jump) {
    const button = document.querySelector("#damage-button");
    const result = document.querySelector("#damage-result");
    const times = document.querySelector("#damage-times");
    let url;
    let active;

    button.addEventListener("click", async () => {
        const request = new AbortController();
        active = request;
        button.disabled = true;
        times.replaceChildren();
        result.textContent = "正在补帧并分析，请稍候…";
        try {
            const response = await fetch(url, { method: "POST", signal: request.signal });
            const report = await response.json();
            if (active !== request) return;
            if (!response.ok) throw new Error();
            result.textContent = report.cause + "。" + report.detail;
            if (response.headers.get("X-Report-Id")) {
                result.textContent += " 已保存到复盘报告。";
                document.dispatchEvent(new Event("report-saved"));
            } else if (report.origin === "UNAVAILABLE") {
                result.textContent += " 本次未保存。";
            }
            if (Number.isSafeInteger(report.contactMs)) {
                const contact = document.createElement("button");
                contact.type = "button";
                contact.textContent = "疑似命中 · " + formatPosition(report.contactMs);
                contact.addEventListener("click", () => jump(report.contactMs));
                times.append(contact);
            }
            for (const [index, time] of report.times.entries()) {
                const link = document.createElement("button");
                link.type = "button";
                link.textContent = formatPosition(time) + " · " + formatHealth(report.health[index], report.fills?.[index]);
                link.addEventListener("click", () => jump(time));
                times.append(link);
            }
        } catch {
            if (active === request) result.textContent = "未知。分析失败，请重新生成复盘卡后重试。";
        } finally {
            if (active === request) {
                button.disabled = false;
                active = undefined;
            }
        }
    });

    return (id, beforeJobId, afterJobId, context) => {
        active?.abort();
        active = undefined;
        button.disabled = !id;
        result.textContent = id ? "掉血原因未知。1280×720 训练录像请标记 0.4 至 1.6 秒。2880×1800 玩家视角检查小兵连续伤害时，请标记 1.2 至 1.6 秒。其他情况可启动 start-model.cmd 辅助分析。" : "";
        times.replaceChildren();
        const params = new URLSearchParams(context);
        params.set("beforeJobId", beforeJobId);
        params.set("afterJobId", afterJobId);
        url = "/api/replays/" + id + "/damage-analysis?" + params;
    };
}
