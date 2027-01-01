import test from "node:test";
import assert from "node:assert/strict";
import { score, labels } from "./match-quality.mjs";

const csv = `startMs,endMs,label,reason
0,10000,DROP,hit
10000,20000,NEG,full
20000,30000,UNKNOWN,hidden
30000,40000,DROP,hit`;
const review = segments => ({ state: "DONE", progress: { segments, sampled: 4, unreadable: 1 } });

test("count once per bin, exclude broad windows and keep source uncertainty separate", () => {
    const segments = [500, 500, 10000, 20000, 50000].map(t => ({ startMs:t-500, endMs:t+500, cause:"未知" }));
    segments.push({ startMs:30000, endMs:38000, cause:"未知" });
    assert.deepEqual(score(labels(csv), review(segments)), { tp:1, positives:2, fp:1, negatives:1,
        excluded:1, recall:0.5, falsePositiveRate:1, unreadableRate:0.25, unknown:6, reviewed:6, unknownRate:1 });
});

test("reject overlapping labels and incomplete scans, leave empty rates undefined", () => {
    assert.throws(() => labels(csv.replace("10000,20000", "9000,19000")));
    assert.throws(() => score(labels(csv), { state:"RUNNING" }));
    assert.equal(score(labels(csv), review([])).unknownRate, null);
});
