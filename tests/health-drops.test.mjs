import test from "node:test";
import assert from "node:assert/strict";
import { findDrops, readHealth } from "../src/main/resources/static/health-drops.js";

import { formatHealth } from "../src/main/resources/static/replay-display.js";

const signal = new AbortController().signal;
const high = { atMs: 0, health: "HIGH" };
const low = { atMs: 30000, health: "LOW" };

test("same-band drops use disjoint bounds, ignoring jitter and healing", async t => {
    const fill = (min, max = min) => ({ min, max, width: 470 });
    t.mock.method(globalThis, "fetch", async () => Response.json({ health: "HIGH", fill: fill(440, 441) }));
    const start = await readHealth({ id: "a", atMs: 0, statusUrl: "/a" }, signal);
    const next = { atMs: 5000, health: "HIGH", fill: fill(434, 437) };
    const report = await findDrops([start, next, { ...start, atMs: 10000 },
        { ...next, atMs: 15000, fill: fill(434, 438) }], assert.fail, signal);
    assert.deepEqual(report.events, [{ before: start, after: next }]);
    assert.equal(formatHealth("HIGH", start.fill), "高 · 约94%");
    assert.equal(formatHealth("UNKNOWN", fill(352)), "约75%");
    assert.equal(formatHealth("UNKNOWN", null), "未知");
});

test("candidate retains the actual refined and original job IDs for review", async t => {
    t.mock.method(globalThis, "fetch", async url => Response.json({
        health: url === "/end/observations" ? "LOW" : "HIGH",
    }));
    const sample = (id, atMs) => readHealth({ id, atMs, statusUrl: "/" + id }, signal);
    const endpoints = [await sample("start", 0), await sample("end", 30000)];
    const { events } = await findDrops(endpoints, time => sample("detail-" + time, time), signal);
    assert.equal(events.length, 1);
    assert.equal(events[0].before.id, "detail-25000");
    assert.equal(events[0].after.id, "end");
});

test("only refine falling intervals and reuse endpoints", async () => {
    const calls = [];
    const report = await findDrops([high, low, { atMs: 60000, health: "HIGH" }], async atMs => {
        calls.push(atMs);
        return { atMs, health: atMs < 10000 ? "HIGH" : "MEDIUM" };
    }, signal);
    assert.deepEqual(calls, [5000, 10000, 15000, 20000, 25000]);
    assert.deepEqual(report.events.map(e => [e.before.atMs, e.after.atMs]), [[5000, 10000], [25000, 30000]]);
});

test("unknown sample cannot establish a drop", async () => {
    const unknown = { atMs: 30000, health: "UNKNOWN" };
    const report = await findDrops([high, unknown, { ...low, atMs: 60000 }], assert.fail, signal);
    assert.deepEqual(report, { events: [], uncertain: 1 });
});

test("missing detail retains only the coarse interval", async () => {
    const report = await findDrops([high, low], async atMs => ({ atMs, health: "UNKNOWN" }), signal);
    assert.deepEqual(report.events, [{ before: high, after: low, unresolved: true }]);
    assert.equal(report.uncertain, 5);
});

test("stop sampling after cancellation", async () => {
    const request = new AbortController();
    await assert.rejects(findDrops([high, low], async () => {
        request.abort();
        return low;
    }, request.signal), { name: "AbortError" });
});
