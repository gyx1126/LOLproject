import test from "node:test";
import assert from "node:assert/strict";
import { renderKnowledge, referenceUrl } from "../src/main/resources/static/knowledge.js";

test("only vetted HTTPS citations are clickable", () => {
    assert.equal(referenceUrl("https://www.youtube.com/watch?v=1CeMTXdm-ZE"), "https://www.youtube.com/watch?v=1CeMTXdm-ZE");
    for (const value of ["javascript:alert(1)", "本地案例", "https://mobalytics.gg.invalid/", "http://mobalytics.gg/"])
        assert.equal(referenceUrl(value), undefined);
});

test("old reports remain readable, missing evidence produces no cited cards", t => {
    function createElement(tag) {
        return { tag, items: [], append(...items) { this.items.push(...items); } };
    }
    globalThis.document = { createElement };
    t.after(() => { delete globalThis.document; });
    const box = createElement("div");
    renderKnowledge(box, undefined);
    assert.equal(box.items.length, 0);
    renderKnowledge(box, { mode: "SKIPPED", status: "建议未知", cards: [] });
    assert.equal(box.items[0].items.length, 2);
    renderKnowledge(box, { mode: "KEYWORD", status: "参考", cards: [
        { category: "高手案例", fact: "对照", check: "站位", source: "本地", url: "javascript:alert(1)" }
    ] });
    assert.match(box.items[1].items[1].textContent, /关键词/);
    assert.equal(box.items[1].items[2].items[3].tag, "small");
});
