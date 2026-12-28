const observationLabels = {
    health: { HIGH: "高", MEDIUM: "中", LOW: "低" },
    wave: { BOTH: "双方小兵可见", RED_VISIBLE: "红方小兵可见，蓝方未知", BLUE_VISIBLE: "蓝方小兵可见，红方未知" },
    camera: { UPPER_LEFT: "左上", UPPER_RIGHT: "右上", LOWER_LEFT: "左下", LOWER_RIGHT: "右下" },
};

export function formatPosition(atMs) {
    const minutes = String(Math.floor(atMs / 60000)).padStart(2, "0");
    const seconds = ((atMs % 60000) / 1000).toFixed(3).padStart(6, "0");
    return `${minutes}:${seconds}`;
}

export function formatHealth(health, fill) {
    const band = observationLabels.health[health];
    if (!fill) return band ?? "未知";
    const percent = Math.round(50 * (fill.min + fill.max) / fill.width);
    return (band ? band + " · " : "") + "约" + percent + "%";
}

export function showObservation(container, observation) {
    for (const [field, labels] of Object.entries(observationLabels)) {
        container.querySelector(`[data-observation="${field}"]`).textContent = field === "health"
            ? formatHealth(observation.health, observation.fill)
            : labels[observation[field]] ?? "未知";
    }
}
