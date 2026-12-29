import test from "node:test";
import assert from "node:assert/strict";
import { reportQuery } from "../src/main/resources/static/reports.js";

test("filter preserves hero punctuation and includes the entire last local day", () => {
    const query = reportQuery({hero:"  测试&甲 ",opponent:"剑姬",cause:"未知",start:"2026-12-29",end:"2026-12-29"});
    const args = new URLSearchParams(query);
    assert.equal(args.get("hero"), "测试&甲");
    assert.equal(args.get("opponent"), "剑姬");
    assert.equal(args.get("cause"), "未知");
    assert.equal(Number(args.get("from")), new Date(2026,11,29).getTime());
    assert.equal(Number(args.get("until")), new Date(2026,11,30).getTime());
});

test("empty and inverted date ranges", () => {
    const empty = { hero:"", opponent:"", cause:"", start:"", end:"" };
    assert.equal(reportQuery(empty), "");
    assert.throws(() => reportQuery({...empty, start:"2026-12-30",end:"2026-12-29"}));
});
