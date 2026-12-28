import test from "node:test";
import assert from "node:assert/strict";
import { setupDamage } from "../src/main/resources/static/damage.js";

test("jump to refined contact; clear stale hit on an inconclusive review", async t => {
    const button = { addEventListener(_, fn) { this.click = fn; } };
    const links = [];
    const elements = {
        "#damage-button": button,
        "#damage-result": {},
        "#damage-times": { replaceChildren() { links.length = 0; }, append(link) { links.push(link); } },
    };
    globalThis.document = {
        querySelector: id => elements[id],
        createElement: () => ({ addEventListener(_, fn) { this.click = fn; } }),
    };
    t.after(() => { delete globalThis.document; });
    const report = { cause: "疑似防御塔攻击", detail: "回看", times: [1000, 1500, 2000, 2500, 3000],
        health: Array(5).fill("UNKNOWN"), contactMs: 2250 };
    t.mock.method(globalThis, "fetch", async () => Response.json(report));
    let position;
    const reset = setupDamage(time => { position = time; });
    reset("test", "a", "b");
    assert.match(elements["#damage-result"].textContent, /1280×720.*1\.6 秒/);
    assert.match(elements["#damage-result"].textContent, /2880×1800.*小兵.*1\.2 至 1\.6 秒/);
    await button.click();
    assert.equal(links.length, 6);
    assert.match(links[0].textContent, /疑似命中 · 00:02\.250/);
    links[0].click();
    assert.equal(position, 2250);
    links[1].click();
    assert.equal(position, 1000);
    report.contactMs = null;
    report.cause = "未知";
    await button.click();
    assert.equal(links.length, 5);
    assert.ok(links.every(link => !link.textContent.includes("疑似命中")));
});
