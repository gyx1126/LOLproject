package local.lolproject.replay;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LocalVisionChatTests {
    private final ObjectMapper json = new ObjectMapper();
    private final HttpServer server;
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicReference<byte[]> request = new AtomicReference<>();
    private final List<byte[]> frames = List.of(new byte[]{1}, new byte[]{2}, new byte[]{3},
            new byte[]{4}, new byte[]{5});

    LocalVisionChatTests() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    }

    @AfterEach void stop() { server.stop(0); }

    private LocalDamageModel endpoint(int first, int later, String finish, int delay) {
        server.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                int status = calls.incrementAndGet() == 1 ? first : later;
                request.set(exchange.getRequestBody().readAllBytes());
                if (delay > 0) {
                    try { Thread.sleep(delay); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
                }
                var answer = new DamageModel.Finding(DamageModel.Source.CHAMPION, 3, true, true, false);
                var choice = Map.of("finish_reason", finish, "message", Map.of("content", json.writeValueAsString(answer)));
                byte[] bytes = json.writeValueAsBytes(Map.of("choices", List.of(choice)));
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        return new LocalDamageModel(json, new LocalVisionChat(json, server.getAddress().getPort(),
                Duration.ofMillis(delay > 0 ? 300 : 5000)));
    }

    @Test void sendsOrderedFramesAndRecoversOnce() throws Exception {
        var model = endpoint(503, 200, "stop", 0);
        assertEquals(DamageModel.Source.CHAMPION, model.classify(frames).source());
        assertEquals(2, calls.get());
        var body = json.readTree(request.get());
        assertEquals("local-vision", body.path("model").asText());
        assertEquals("json_schema", body.at("/response_format/type").asText());
        var content = body.at("/messages/0/content");
        assertEquals(6, content.size());
        for (int i = 0; i < 5; i++) {
            assertEquals("data:image/jpeg;base64," + java.util.Base64.getEncoder().encodeToString(frames.get(i)),
                    content.get(i).at("/image_url/url").asText());
        }
        assertTrue(content.get(5).path("text").asText().contains("sameTarget"));
    }

    @Test void stopsAfterTwoBusyResponses() {
        var model = endpoint(429, 503, "stop", 0);
        assertThrows(IOException.class, () -> model.classify(frames));
        assertEquals(2, calls.get());
    }

    @Test void noRetryForTruncatedResponse() {
        var model = endpoint(200, 200, "length", 0);
        assertThrows(IOException.class, () -> model.classify(frames));
        assertEquals(1, calls.get());
    }

    @Test void noRetryAfterTimeout() {
        var model = endpoint(200, 200, "stop", 900);
        assertThrows(IOException.class, () -> model.classify(frames));
        assertEquals(1, calls.get());
    }

    @Test void rejectsMissingImagesAndInvalidIndexes() throws Exception {
        var model = endpoint(200, 200, "stop", 0);
        assertThrows(IOException.class, () -> model.classify(frames.subList(0, 4)));
        assertEquals(0, calls.get());
        var unknown = new DamageModel.Finding(DamageModel.Source.UNKNOWN, 0, false, false, false);
        String valid = json.writeValueAsString(unknown);
        assertEquals(unknown, model.parse(valid));
        assertThrows(IOException.class, () -> model.parse(valid.replace(":0", ":6")));
        assertThrows(IOException.class, () -> model.parse(valid + valid));
        assertThrows(IOException.class, () -> model.parse(valid.replace("{", "{\"mixed\":true,")));
    }
}
