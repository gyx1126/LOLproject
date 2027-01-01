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
    MatchReviews.Status status(@PathVariable UUID id) throws IOException { return reviews.status(id); }

    @DeleteMapping
    MatchReviews.Status cancel(@PathVariable UUID id) { return reviews.cancel(id); }

    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    MatchReviews.Status start(@PathVariable UUID id, @RequestParam(defaultValue = "") String hero,
            @RequestParam(defaultValue = "") String opponent, @RequestParam(defaultValue = "") String patch,
            @RequestParam(defaultValue = "") String focus) {
        if (List.of(hero, opponent, patch, focus).stream().anyMatch(v -> v.length() > 64))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "复盘条件最多 64 个字符。");
        // A single lane position cannot describe an entire match.
        return reviews.start(id, new TradeAgent.Context(patch.strip(), hero.strip(), opponent.strip(), ""), focus.strip());
    }
}
