package local.lolproject.replay;

import java.util.UUID;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
class MatchProgressController {
    private final MatchStreams streams;
    MatchProgressController(MatchStreams streams) { this.streams = streams; }

    // Once streaming has started, the disconnected peer cannot receive an error body.
    @ExceptionHandler(java.io.IOException.class)
    void disconnected(java.io.IOException error) {
        org.slf4j.LoggerFactory.getLogger(getClass()).debug("Progress stream disconnected: {}", error.toString());
    }

    @GetMapping(value = "/api/replays/{id}/match-review/events", produces = "text/event-stream")
    SseEmitter events(@PathVariable UUID id, @RequestParam UUID runId,
            @RequestHeader(value = "Last-Event-ID", defaultValue = "0") long last,
            @RequestParam(defaultValue = "0") long after) {
        return streams.open(id, runId, Math.max(last, after));
    }
}
