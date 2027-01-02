import {setTimeout as sleep} from 'node:timers/promises';
// Run only against the disposable local server created by pressure.ps1.
const base="http://127.0.0.1:18764/api", id=process.argv[2];
const get=async path=>{const r=await fetch(base+path);if(!r.ok)throw Error(path+" "+r.status);return r.json()};
const p95=a=>a.sort((x,y)=>x-y)[Math.ceil(a.length*.95)-1];
const clock=()=>performance.now();
const submit=async i=>{
 const r=await fetch(base+"/replays/"+id+"/frame-jobs?atMs="+(500+i*420),{method:"POST"});
 const b=await r.json();
 if(r.status===429){retries++; if(r.headers.has("Retry-After")) hinted++;return;}
 if(!r.ok)throw Error(JSON.stringify(b));
 pending.set(b.id,clock());
};
let retries=0,hinted=0,peak=0,active=0,missing=0;
const starts=[];
const pending=new Map(), waits=[], history=[], end=[];
await get("/reports");
const start=clock();
let backlog=(await Promise.all(Array.from({length:30},async(_,i)=>{// each rejection is retried in the second phase
 await submit(i);return i})));
const initial=pending.size;
const seen=new Set();
for(const key of pending.keys())seen.add((await get("/frame-jobs/"+key)).atMs);
backlog=backlog.filter(i=>!seen.has(500+i*420));
let retryAt=0;
while(end.length<30){
 if(clock()-start>150000)throw Error("timeout");
 const t=clock();await get("/reports");history.push(clock()-t);
 const q=await get("/frame-jobs/queue");
 peak=Math.max(peak,q.queued);active=Math.max(active,q.running);
 await Promise.all([...pending].map(async ([key,at])=>{
 const job=await get("/frame-jobs/"+key);
 if(job.state==="FAILED")throw Error("failed");
 if(at!==null&&job.state!=="QUEUED"){waits.push(clock()-at);starts.push(clock()-start);pending.set(key,null);if(job.state==="SUCCEEDED")missing++}
 if(job.state==="SUCCEEDED"){pending.delete(key);end.push(clock()-start)}
 }));
 if(backlog.length&&clock()>=retryAt){
 const size=pending.size;await submit(backlog[0]);if(pending.size>size)backlog.shift();
 retryAt=clock()+200;
 }
 await sleep(50);
}
console.log(JSON.stringify({initial,firstRejected:30-initial,retries,hinted,peak,active,missing,done:end.length,ms:end.at(-1),throughput:30000/end.at(-1),waitP95:p95(waits),fromBurstP95:p95(starts),completionP95:p95(end),historyP95:p95(history)}));
