import test from "node:test";
import assert from "node:assert/strict";
import { runBatch } from "../src/main/resources/static/batch.js";

test("sample strictly before the end and cap at fifteen minutes", async () => {
    for (const [duration, count] of [[0.5, 1], [30, 1], [30.1, 2], [299.47, 10], [900, 30], [1800, 30]]) {
        const frames = [];
        await runBatch(duration, new AbortController().signal, async time => time,
            (time, index, total) => {
                assert.equal(index, frames.length + 1);
                assert.equal(total, count);
                frames.push(time);
            });
        assert.deepEqual(frames, Array.from({ length: count }, (_, index) => index * 30000));
    }
});

test("cancel during extraction suppresses stale results and further requests", async () => {
    const controller = new AbortController();
    let calls = 0;
    await assert.rejects(runBatch(90, controller.signal, async () => {
        calls++;
        controller.abort();
    }, assert.fail), { name: "AbortError" });
    assert.equal(calls, 1);
});

test("stop dispatch at first failure and keep earlier results", async () => {
    const shown = [];
    await assert.rejects(runBatch(120, new AbortController().signal, async time => {
        if (time === 30000) throw new Error("queue full");
        return time;
    }, time => shown.push(time)), /queue full/);
    assert.deepEqual(shown, [0]);
});
