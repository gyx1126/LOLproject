import assert from "node:assert/strict";
import {randomUUID} from "node:crypto";
import {setTimeout as sleep} from "node:timers/promises";
const url = process.argv[2];
const job = await (await fetch(url, {method:"POST"})).json();
assert.ok(job.runId);
const events = url + "/events?runId=" + job.runId;
assert.equal((await fetch(events.replace(job.replayId, randomUUID()))).status,404);
assert.equal((await fetch(events.replace(job.runId, randomUUID()))).status,404);
async function first(after) {
    const r = await fetch(events, {headers:{"Last-Event-ID":String(after)},signal:AbortSignal.timeout(10000)});
    assert.equal(r.status,200);
    let buffer = "";
    for await (const part of r.body.pipeThrough(new TextDecoderStream())) {
        buffer += part;
        if (!buffer.includes("\n\n")) continue;
        const id = +buffer.match(/^id:(.*)$/m)[1];
        assert.ok(id > after);
        const item = JSON.parse(buffer.match(/^data:(.*)$/m)[1]);
        assert.equal(item.runId,job.runId);
        assert.equal(item.replayId,job.replayId);
        assert.ok(["QUEUED","RUNNING"].includes(item.state));
        return id;
    }
    assert.fail("no snapshot");
}
const ids = await Promise.all(Array.from({length:20},()=>first(0)));
await sleep(500);
await first(ids[0]);
await sleep(5000);
console.log("isolation, 20 disconnects, reconnect OK", (await (await fetch(url)).json()).state);
