package local.lolproject.replay;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
record RabbitSettings(boolean enabled, int port, String queue, int consumers, int prefetch) {
    RabbitSettings(@Value("${replay.rabbit.enabled:false}") boolean enabled,
                   @Value("${replay.rabbit.port:5672}") int port,
                   @Value("${replay.rabbit.queue:lol.frames}") String queue,
                   @Value("${replay.rabbit.consumers:1}") int consumers,
                   @Value("${replay.rabbit.prefetch:1}") int prefetch) {
        this.enabled = enabled;
        this.port = port;
        this.queue = queue;
        this.consumers = consumers;
        this.prefetch = prefetch;
        if (enabled && (port < 1 || port > 65535 || consumers < 1 || consumers > 4 || prefetch < 1
                || prefetch > 9 || !queue.matches("[a-zA-Z0-9_.-]{1,120}") || queue.startsWith("amq.")))
            throw new IllegalArgumentException("请检查 RabbitMQ 端口、队列名、并发及预取配置");
    }
}
