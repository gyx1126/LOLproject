package local.lolproject.replay;

import java.io.IOException;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
class ReviewWorkflowController {
    private final ReviewWorkflow workflow;

    ReviewWorkflowController(ReviewWorkflow workflow) {
        this.workflow = workflow;
    }

    @PostMapping("/api/replays/{replayId}/auto-review")
    ReviewWorkflow.Result run(@PathVariable UUID replayId, @RequestParam long startMs,
            @RequestParam(defaultValue = "") String patch, @RequestParam(defaultValue = "") String hero,
            @RequestParam(defaultValue = "") String opponent, @RequestParam(defaultValue = "") String lane,
            @RequestParam(defaultValue = "") String focus)
            throws IOException {
        if (List.of(patch, hero, opponent, lane, focus).stream().anyMatch(s -> s.length() > 64))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "复盘条件最多 64 个字符。");
        try {
            return workflow.run(replayId, startMs,
                    new TradeAgent.Context(patch.strip(), hero.strip(), opponent.strip(), lane.strip()), focus.strip());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "自动复盘已中断。");
        }
    }

    @ExceptionHandler(ResponseStatusException.class)
    ProblemDetail requestFailed(ResponseStatusException failure) {
        return failure.getBody();
    }
}
