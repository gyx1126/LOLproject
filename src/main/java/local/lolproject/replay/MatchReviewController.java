package local.lolproject.replay;

import java.io.IOException;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/replays/{id}/match-review")
class MatchReviewController {
    private final MatchReviews reviews;
    MatchReviewController(MatchReviews reviews) { this.reviews = reviews; }

    @GetMapping
    MatchRunStore.Status status(@PathVariable UUID id, @RequestParam(required = false) UUID runId)
            throws IOException { return reviews.status(id, runId); }

    @GetMapping("/legacy")
    MatchRunStore.Status legacy(@PathVariable UUID id) throws IOException { return reviews.legacy(id); }

    @DeleteMapping
    MatchRunStore.Status cancel(@PathVariable UUID id, @RequestParam(required = false) UUID runId) { return reviews.cancel(id, runId); }

    @ExceptionHandler(ResponseStatusException.class)
    org.springframework.http.ResponseEntity<org.springframework.http.ProblemDetail> error(ResponseStatusException e) {
        var response = org.springframework.http.ResponseEntity.status(e.getStatusCode());
        if (e.getStatusCode().value() == 429) response.header("Retry-After", "5");
        return response.body(e.getBody());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    MatchRunStore.Status start(@PathVariable UUID id, @RequestParam(defaultValue = "") String hero,
            @RequestParam(defaultValue = "") String opponent, @RequestParam(defaultValue = "") String patch,
            @RequestParam(defaultValue = "") String focus) {
        if (List.of(hero, opponent, patch, focus).stream().anyMatch(v -> v.length() > 64))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "复盘条件最多 64 个字符。");
        // A single lane position cannot describe an entire match.
        return reviews.start(id, new TradeAgent.Context(patch.strip(), hero.strip(), opponent.strip(), ""), focus.strip());
    }
}
