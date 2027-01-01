import { readFileSync } from "node:fs";
import { join } from "node:path";
import { pathToFileURL } from "node:url";

export function labels(csv) {
    const [header, ...rows] = csv.trim().split(/\r?\n/);
    if (header !== "startMs,endMs,label,reason" || !rows.length) throw Error("缺少标注");
    let last = 0;
    return rows.map(row => {
        const [a, b, label, reason] = row.split(",");
        const start = Number(a), end = Number(b);
        if (!a || !Number.isSafeInteger(start) || start < last || end !== start + 10000 ||
                !["DROP", "NEG", "UNKNOWN"].includes(label) || !reason) throw Error("标注异常 " + row);
        last = end;
        return { start, end, label };
    });
}

export function score(bins, result) {
    if (result.state !== "DONE") throw Error("复盘未完成");
    const { segments, sampled, unreadable } = result.progress;
    const ratio = (a, b) => b ? a / b : null;
    const points = segments.filter(s => s.endMs > s.startMs && s.endMs - s.startMs <= 1600)
        .map(s => (s.startMs + s.endMs) / 2);
    let tp = 0, fp = 0, positives = 0, negatives = 0;
    for (const { start, end, label } of bins) {
        const hit = points.some(t => t >= start && t < end);
        if (label === "DROP") { positives++; if (hit) tp++; }
        if (label === "NEG") { negatives++; if (hit) fp++; }
    }
    const unknown = segments.filter(s => !s.cause || s.cause === "未知").length;
    return { tp, positives, fp, negatives, excluded: bins.length - positives - negatives,
        recall: ratio(tp, positives), falsePositiveRate: ratio(fp, negatives),
        unreadableRate: ratio(unreadable, sampled), unknown, reviewed: segments.length,
        unknownRate: ratio(unknown, segments.length) };
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
    const root = process.argv[2] ?? "data/match-quality";
    const bins = labels(readFileSync(join(root, "labels.csv"), "utf8"));
    for (const version of ["before", "after"]) {
        const read = file => readFileSync(join(root, version, file), "utf8");
        console.log(version, { ...score(bins, JSON.parse(read("progress.json"))), ms: Number(read("time.txt")) });
    }
}
