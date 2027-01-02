import test from "node:test";
import assert from "node:assert/strict";
import { setupMatch, summary } from "../src/main/resources/static/match.js";

test("summaries distinguish unsampled candidates, missing health and interrupted scans", () => {
    const stats = { sampled: 57, total: 57, candidates: 19, unreadable: 7, segments: [{}, {}, {}] };
    assert.match(summary("DONE", stats), /未知 7 帧.*另有 16 段未细查/);
    assert.match(summary("STOPPED", stats, "已停止"), /^已停止/);
    assert.match(summary("DONE", { ...stats, candidates: 0, segments: [] }), /来源未知/);
});

test("switching replay discards old results and jump links target the new recording", async t => {
    const nodes = {};
    const element = () => ({
        removeAttribute() {}, links: [], append(item) { this.links.push(item); }, replaceChildren() { this.links = []; }
    });
    globalThis.document = {
        querySelector: key => nodes[key] ??= element(),
        createElement: element,
    };
    t.after(() => { delete globalThis.document; });
    const pending = [];
    t.mock.method(globalThis, "fetch", (url, options) => new Promise(resolve => pending.push({ url, options, resolve })));
    const video = { pause() {}, focus() {} };
    let report;
    const reset = setupMatch(video, id => { report = id; });
    reset("one");
    reset("two");
    assert.equal(pending[0].options.signal.aborted, true);
    const segment = { startMs: 10, endMs: 1410, jumpMs: 835, cause: "未知", reportId: "new" };
    pending[1].resolve(Response.json({ replayId: "two", state: "DONE", progress:
        { sampled: 2, total: 2, candidates: 1, unreadable: 0, segments: [segment] } }));
    pending[0].resolve(Response.json({ replayId: "one", state: "IDLE" }));
    await new Promise(resolve => setImmediate(resolve));
    const row = nodes["#match-segments"].links[0];
    row.links[0].onclick();
    assert.equal(video.currentTime, .835);
    row.links[1].onclick();
    assert.equal(report, "new");
});

test("adaptive progress shows the budget and separates extra frames", () => {
    assert.match(summary("RUNNING", {total:0}), /关键帧/);
    assert.match(summary("RUNNING", {sampled:405, total:405, unreadable:74, adaptive:true,
        extraSamples:24, planned:10, candidates:41, segments:[{}]}), /加密采样 24 帧.*计划细查 10 段.*已细查 1 段/);
});

test("queued replay cancels its own run and switching videos clears the run id", async t => {
    const nodes = {};
    globalThis.document = {
        querySelector: key => nodes[key] ??= { removeAttribute() {}, replaceChildren() {} },
        dispatchEvent() {}
    };
    t.after(() => { delete globalThis.document; });
    const calls = [];
    t.mock.method(globalThis, "fetch", async (url, options) => {
        calls.push([url, options.method]);
        return Response.json({ replayId: calls.length === 3 ? "other" : "one",
            runId: "job1", state: calls.length === 1 ? "QUEUED" : "STOPPED", message: "" });
    });
    const reset = setupMatch({}, () => {});
    reset("one");
    await new Promise(resolve => setImmediate(resolve));
    assert.equal(nodes["#match-start"].textContent, "停止整局复盘");
    nodes["#match-start"].onclick();
    await new Promise(resolve => setImmediate(resolve));
    assert.deepEqual(calls[1], ["/api/replays/one/match-review?runId=job1", "DELETE"]);
    reset("other");
    await new Promise(resolve => setImmediate(resolve));
    assert.ok(!calls[2][0].includes("runId"));
});
