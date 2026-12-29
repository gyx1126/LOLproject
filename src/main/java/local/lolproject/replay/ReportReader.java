package local.lolproject.replay;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import static local.lolproject.replay.ReportStore.*;

@Service
final class ReportReader implements AutoCloseable {
    private final ReportStore store;
    private final MysqlFrameJobStore mysql;
    final ReportCache cache;

    ReportReader(ReportStore store, CatalogDatabase db, ObjectMapper json,
                 @Value("${replay.redis.enabled:false}") boolean enabled,
                 @Value("${replay.redis.port:6379}") int port,
                 @Value("${replay.redis.password:}") String password) {
        this.store = store;
        mysql = db instanceof MysqlFrameJobStore m ? m : null;
        cache = enabled && mysql != null ? new ReportCache(json, port, password) : null;
    }

    Page search(Filter filter, int page, int size) {
        if (cache == null || cache.bypassed()) return store.search(filter, page, size);
        return cache.read(mysql.reportGeneration(), List.of("page", filter, page, size),
                Page.class, () -> store.search(filter, page, size));
    }

    Optional<Detail> find(UUID id) {
        if (cache == null || cache.bypassed()) return store.find(id);
        return Optional.ofNullable(cache.read(mysql.reportGeneration(), List.of("detail", id),
                Detail.class, () -> store.find(id).orElse(null)));
    }

    public void close() {
        if (cache != null) cache.close();
    }
}
