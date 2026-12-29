import test from "node:test";
import assert from "node:assert/strict";
import { describe, taskSummary, queueSummary } from "../src/main/resources/static/library.js";

test("queue counts delayed messages only once and warns when capacity is reached", () => {
    const summary = queueSummary({ queued: 7, delayed: 2, running: 2, capacity: 9, failed: 21 });
    assert.match(summary, /在途 9\/9.*等待重试 2.*失败 21.*20 项.*队列已满/);
});

test("history reports all submitted tasks, including failures", () => {
    assert.equal(taskSummary({ queued: 1, running: 2, succeeded: 5, failed: 1 }),
        "抽帧成功 5/9 · 排队 1 · 处理中 2 · 失败 1");
    assert.equal(taskSummary({ queued: 0, running: 0, succeeded: 0, failed: 0 }), "暂无抽帧任务");
});

test("history tolerates missing metadata and long recordings", () => {
    assert.match(describe({ bytes: 1, importedAt: 1 }), /时长未知.*分辨率未知.*1 KB/);
    assert.match(describe({ bytes: 1048576, durationMs: 3660000, width: 2880, height: 1800, importedAt: 1 }),
        /61:00.*2880 × 1800.*1.0 MB/);
});
