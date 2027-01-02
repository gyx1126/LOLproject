import test from "node:test";
import assert from "node:assert/strict";
import { followMatch } from "../src/main/resources/static/match-stream.js";

test("reject stale and foreign snapshots, resume sequence, fall back once", t => {
    const opened = [], drawn = [];
    class Stream {
        constructor(url) { this.url = url; opened.push(this); }
        close() { this.closed = true; }
        addEventListener() {}
        send(id, runId = "run", replayId = "video") {
            this.onmessage({lastEventId:String(id), data:JSON.stringify({runId,replayId,state:"RUNNING"})});
        }
    }
    globalThis.EventSource = Stream;
    t.after(() => { delete globalThis.EventSource; });
    t.mock.timers.enable({apis:["setTimeout"]});
    let polls = 0;
    const stop = followMatch("video","run", s => drawn.push(s), () => polls++);
    opened[0].send(4);
    opened[0].send(3);
    opened[0].send(5,"other");
    opened[0].send(6,"run","other");
    opened[0].onerror();
    t.mock.timers.tick(800);
    assert.ok(opened[0].closed);
    assert.match(opened[1].url,/after=4$/);
    opened[0].send(7);
    opened[1].send(5);
    t.mock.timers.tick(8000);
    assert.equal(polls,1);
    assert.equal(drawn.length,2);
    assert.ok(opened[1].closed);
    stop();
    opened[1].send(8);
    assert.equal(drawn.length,2);
});
