package local.lolproject.replay;

import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@Component
final class DecodeBudget {
    private final Semaphore permits;

    DecodeBudget(RabbitSettings settings) {
        permits = new Semaphore(settings.enabled() ? settings.consumers() : 1, true);
    }

    interface Permit extends AutoCloseable { @Override void close(); }

    Permit acquire(long wait, TimeUnit unit) throws InterruptedException {
        if (!permits.tryAcquire(wait, unit))
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "解码资源繁忙，请稍后重试。");
        return permits::release;
    }
}
