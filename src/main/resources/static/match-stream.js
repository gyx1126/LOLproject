// A reconnect requests the latest snapshot, not a replay of intermediate events.
export function followMatch(replay, run, update, fallback) {
    let source, timer, closed = false, last = 0, failures = 0;
    function close() {
        clearTimeout(timer);
        source?.close();
        source = null;
    }
    function retry() {
        close();
        if (closed) return;
        if (++failures >= 2) fallback();
        else timer = setTimeout(connect, 800);
    }
    function connect() {
        if (closed) return;
        try {
            const opened = performance.now();
            const stream = source = new EventSource("/api/replays/" + replay +
                "/match-review/events?runId=" + encodeURIComponent(run) + "&after=" + last);
            function alive() {
                if (source !== stream) return;
                clearTimeout(timer);
                timer = setTimeout(retry, 8000);
            }
            alive();
            stream.addEventListener("ping", () => {
                if (source === stream) { failures = 0; alive(); }
            });
            stream.onerror = () => { if (source === stream) retry(); };
            stream.onmessage = event => {
                if (source !== stream) return;
                const seq = Number(event.lastEventId);
                if (!Number.isSafeInteger(seq) || seq <= last) return;
                let result;
                try { result = JSON.parse(event.data); } catch { retry(); return; }
                if (result?.replayId !== replay || result.runId !== run) return;
                if (last && stream.readyState === 1 && performance.now() - opened > 5000) failures = 0;
                last = seq;
                alive();
                update(result);
                if (!["RUNNING","QUEUED"].includes(result.state)) close();
            };
        } catch { retry(); }
    }
    connect();
    return () => { closed = true; close(); };
}
