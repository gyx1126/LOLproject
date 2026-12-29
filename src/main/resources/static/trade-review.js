import { setupDamage } from "./damage.js";
import { formatPosition, showObservation } from "./replay-display.js";

const healthChanges = {
    FILL_DROP: "后帧血条比例下降",
    LOWER_BAND: "后帧比前帧低一档或更多",
    HIGHER_BAND: "后帧比前帧高一档或更多",
    SAME_BAND: "前后同档",
};

export function createTradeReview(jumpToEvidence) {
    const resetDamage = setupDamage(jumpToEvidence);
    const generate = document.querySelector("#generate-trade-review");
    const status = document.querySelector("#trade-status");
    const card = document.querySelector("#trade-card");
    const template = document.querySelector("#trade-evidence-template");
    const evidenceList = document.querySelector("#trade-evidence");
    const health = document.querySelector("#trade-health");
    const slots = {
        before: { label: "换血前", mark: document.querySelector("#mark-trade-before") },
        after: { label: "换血后", mark: document.querySelector("#mark-trade-after") },
    };
    const fields = document.querySelectorAll("#case-context [name]");
    for (const field of fields) {
        field.addEventListener("input", () => {
            clearCard();
            updateControls();
        });
    }
    let replayId;
    let candidateNote = "";
    let currentFrame;
    let request;

    function updateControls() {
        for (const slot of Object.values(slots)) {
            slot.mark.disabled = !currentFrame;
            const time = slot.frame ? `（${formatPosition(slot.frame.atMs)}）` : "";
            slot.mark.textContent = `标为${slot.label}${time}`;
        }
        generate.disabled = !slots.before.frame || !slots.after.frame
            || slots.before.frame.atMs >= slots.after.frame.atMs || Boolean(request);
    }

    function clearCard() {
        resetDamage();
        request?.abort();
        request = undefined;
        card.hidden = true;
        evidenceList.replaceChildren();
        status.textContent = "";
    }

    for (const slot of Object.values(slots)) {
        slot.mark.addEventListener("click", () => {
            slot.frame = currentFrame;
            if (candidateNote) candidateNote = "已手动调整标记，请核对原片。";
            clearCard();
            updateControls();
            status.textContent = slots.before.frame && slots.after.frame && generate.disabled
                ? "换血前的时间必须早于换血后，请重新标记。"
                : `已标记${slot.label} ${formatPosition(currentFrame.atMs)}。`;
        });
    }

    generate.addEventListener("click", () => generateReview(false));

    async function generateReview(fromCandidate) {
        clearCard();
        const active = new AbortController();
        request = active;
        updateControls();
        status.textContent = "正在生成换血复盘…";
        const params = new URLSearchParams({
            beforeJobId: slots.before.frame.id,
            afterJobId: slots.after.frame.id,
        });
        for (const field of fields) params.set(field.name, field.value.trim());
        try {
            const response = await fetch(`/api/replays/${encodeURIComponent(replayId)}/trade-analysis?${params}`, {
                signal: active.signal,
            });
            const report = await response.json();
            if (request !== active) return;
            if (!response.ok) {
                status.textContent = report.detail ?? "生成失败，请重试。";
                return;
            }
            const { review, hint, example } = report;
            document.querySelector("#trade-hint").textContent = hint;
            let message = report.status;
            if (example) {
                const { patch, hero, opponent, lane } = example.context;
                message += ` ${patch} · ${hero} 对 ${opponent} · ${lane}。`;
                message += ` ${example.source}（${example.timestamp}） · ${example.action}`;
            }
            const result = document.querySelector("#case-result");
            result.textContent = message;
            if (example && /^https:\/\/www\.youtube\.com\/watch\?v=[\w-]{11}$/.test(example.source)) {
                const [minutes, seconds] = example.timestamp.split(":").map(Number);
                const link = document.createElement("a");
                link.href = example.source + "&t=" + (minutes * 60 + seconds) + "s";
                link.target = "_blank";
                link.rel = "noopener noreferrer";
                link.textContent = "回看高手片段 " + example.timestamp + "（YouTube）";
                result.textContent = report.status + " " + example.action + " ";
                result.append(link);
            }
            for (const [role, slot] of Object.entries(slots)) {
                const evidence = review[role];
                const fragment = template.content.cloneNode(true);
                const jump = fragment.querySelector("button");
                jump.textContent = `${slot.label} ${formatPosition(evidence.atMs)}`;
                jump.addEventListener("click", () => jumpToEvidence(evidence.atMs));
                showObservation(fragment, evidence.observation);
                evidenceList.append(fragment);
            }
            health.textContent = healthChanges[review.healthChange] ?? "未知";
            const note = document.querySelector("#drop-context");
            note.hidden = !candidateNote;
            note.textContent = candidateNote;
            resetDamage(replayId, slots.before.frame.id, slots.after.frame.id, params);
            card.hidden = false;
            if (fromCandidate) card.scrollIntoView({ block: "start" });
            status.textContent = "已生成换血复盘。";
        } catch {
            if (request === active) status.textContent = "无法生成复盘，请确认本地服务仍在运行后重试。";
        } finally {
            if (request === active) {
                request = undefined;
                updateControls();
            }
        }
    }

    return {
        reviewCandidate(before, after, unresolved) {
            slots.before.frame = before;
            slots.after.frame = after;
            candidateNote = unresolved
                ? "中间画面不清，具体时间未知，请核对原片。"
                : "根据血条下降生成，请核对原片。";
            status.scrollIntoView({ block: "center" });
            return generateReview(true);
        },
        reset(id) {
            candidateNote = "";
            replayId = id;
            for (const field of fields) field.value = "";
            currentFrame = undefined;
            for (const slot of Object.values(slots)) slot.frame = undefined;
            clearCard();
            updateControls();
        },
        setFrame(frame) {
            currentFrame = frame;
            updateControls();
        },
    };
}
