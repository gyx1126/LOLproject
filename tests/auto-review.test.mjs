import test from "node:test";
import assert from "node:assert/strict";
import { setupAutoReview } from "../src/main/resources/static/auto-review.js";

test("auto review ignores an old response after switching replays and separates history from evidence", async t => {
    const element = () => ({
        links: [],
        addEventListener(event, handler) { this[event] = handler; },
        replaceChildren() { this.links = []; },
        append(link) { this.links.push(link); },
    });
    const elements = {};
    globalThis.document = {
        querySelector: id => elements[id] ??= element(),
        querySelectorAll: () => [{ name: "hero", value: "剑姬" }],
        createElement: element,
    };
    t.after(() => { delete globalThis.document; });
    const video = { addEventListener(name, fn) { this["on" + name] = fn; }, currentTime: 8.35, pause() {}, focus() {} };
    const reset = setupAutoReview(video);
    const button = elements["#auto-review"];
    const pending = [];
    t.mock.method(globalThis, "fetch", (url, options) => new Promise(resolve => pending.push({ url, options, resolve })));
    reset("one");
    video.onloadedmetadata();
    const first = button.click();
    assert.equal(button.disabled, true);
    reset("two");
    assert.equal(pending[0].options.signal.aborted, true);
    video.onloadedmetadata();
    const next = button.click();
    const request = pending[1];
    assert.match(request.url, /two\/auto-review\?startMs=8350/);
    assert.equal(new URL(request.url, "http://localhost").searchParams.get("hero"), "剑姬");
    request.resolve(Response.json({ damage: { cause: "未知", detail: "证据不足" }, steps: [],
        samples: [{ atMs: 8350, observation: { health: "UNKNOWN" } }],
        history: [{ startMs: 2500, cause: "疑似小兵攻击" }] }));
    await next;
    pending[0].resolve(Response.json({ detail: "旧录像" }, { status: 400 }));
    await first;
    assert.match(elements["#auto-status"].textContent, /^未知。证据不足.*未保存/);
    assert.equal(elements["#auto-evidence"].links.length, 1);
    elements["#auto-history"].links[0].click();
    assert.equal(video.currentTime, 2.5);
    assert.equal(button.disabled, false);
});
