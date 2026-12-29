package local.lolproject.replay;

import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class ReportController {
    private final ReportReader reports;

    ReportController(ReportReader reports) { this.reports = reports; }

    @GetMapping("/api/reports")
    ResponseEntity<ReportStore.Page> history(@RequestParam(defaultValue = "") String hero,
            @RequestParam(defaultValue = "") String opponent, @RequestParam(defaultValue = "") String cause,
            @RequestParam(required = false) Long from, @RequestParam(required = false) Long until,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "5") int size) {
        if (page < 1 || size < 1 || size > 50 || (from != null && until != null && from >= until)
                || hero.length() > 64 || opponent.length() > 64 || cause.length() > 64) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请检查筛选范围和分页参数");
        }
        var filter = new ReportStore.Filter(hero.strip(), opponent.strip(), cause.strip(), from, until);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(reports.search(filter, page, size));
    }

    @GetMapping("/api/reports/{id}")
    ResponseEntity<ReportStore.Detail> detail(@PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(reports.find(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "报告不存在")));
    }
}
