import assert from "node:assert/strict";
import { setTimeout as sleep } from "node:timers/promises";
const [url, mode] = process.argv.slice(2);
const signal = AbortSignal.timeout(120000);
async function get(path, method = "GET") {
    const r = await fetch(path, {method, signal});
    assert.ok(r.ok, String(r.status));
    return r;
}
const job = await (await get(url, "POST")).json();
const query = "?runId=" + job.runId;
const times = new Map(), ends = [];
let requests = 0;
const start = performance.now();
async function watch(index) {
    const push = index && mode === "sse";
    let seq = 0;
    function seen(s) {
        assert.equal(s.runId, job.runId);
        assert.equal(s.replayId, job.replayId);
        const key = s.state + "/" + s.progress?.sampled + "/" + s.progress?.segments.length;
        if (!times.has(key)) times.set(key, new Map());
        const row = times.get(key);
        if (!row.has(index)) row.set(index, performance.now());
        if (["RUNNING","QUEUED"].includes(s.state)) return false;
        assert.equal(s.state, "DONE");
        ends[index] = performance.now();
        return true;
    }
    if (push) {
        requests++;
        const r = await get(url + "/events" + query);
        let line = "";
        for await (const chunk of r.body.pipeThrough(new TextDecoderStream())) {
            line += chunk;
            const events = line.replaceAll("\r\n","\n").split("\n\n");
            line = events.pop();
            for (const e of events) {
                const data = e.match(/^data:(.*)$/m);
                if (!data || e.includes("event:ping")) continue;
                const id = +e.match(/^id:(.*)$/m)[1];
                assert.ok(id > seq);
                seq = id;
                if (seen(JSON.parse(data[1]))) return;
            }
        }
        assert.fail("early EOF");
    }
    do {
        if (index) requests++;
        if (seen(await (await get(url + query)).json())) return;
        await sleep(index ? 1500 : 50);
    } while (true);
}
await Promise.all(Array.from({length:21}, (_,i)=>watch(i)));
const delays = ends.slice(1).map(v=>Math.max(0,v-ends[0])).sort((a,b)=>a-b);
const rows = [...times.values()].filter(row=>row.has(0));
console.log(JSON.stringify({mode, requests, elapsed:Math.round(performance.now()-start),
    coverage:rows.reduce((sum,row)=>sum+row.size-1,0), possible:rows.length*20,
    terminalP95:Math.round(delays[18]), terminalMedian:Math.round(delays[9])}));
