package local.lolproject.replay;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Map;
import java.util.List;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.data.message.*;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** Damage-only llama.cpp protocol. Never follow redirects or use a system proxy. */
@Component
final class LocalVisionChat implements ChatModel {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(LocalVisionChat.class);
    private final ObjectMapper json;
    private final URI endpoint;
    private final Duration timeout;
    private final HttpClient client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
            .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(3)).build();

    @Autowired
    LocalVisionChat(ObjectMapper json) {
        this(json, 18081, Duration.ofSeconds(120));
    }

    LocalVisionChat(ObjectMapper json, int port, Duration timeout) {
        this.json = json;
        this.endpoint = URI.create("http://127.0.0.1:" + port + "/v1/chat/completions");
        this.timeout = timeout;
    }

    @Override
    public ChatResponse doChat(ChatRequest request) {
        if (request.messages().size() != 1 || !(request.messages().getFirst() instanceof UserMessage user)) {
            throw new IllegalArgumentException("Expected a single multimodal request");
        }
        var content = new ArrayList<Map<String, ?>>();
        for (var item : user.contents()) {
            if (item instanceof ImageContent image && image.image().base64Data() != null) {
                String url = "data:image/jpeg;base64," + image.image().base64Data();
                content.add(Map.of("type", "image_url", "image_url", Map.of("url", url)));
            } else if (item instanceof TextContent text) {
                content.add(Map.of("type", "text", "text", text.text()));
            } else throw new IllegalArgumentException("Unsupported content");
        }
        var flag = Map.of("type", "boolean");
        var properties = Map.of("source", Map.of("type", "string", "enum", DamageModel.Source.values()),
                "hitFrame", Map.of("type", "integer"), "sameTarget", flag, "clearHit", flag, "mixed", flag);
        var schema = Map.of("type", "object", "properties", properties, "required", properties.keySet(),
                "additionalProperties", false);
        var payload = Map.of("model", "local-vision", "temperature", 0, "max_tokens", 128,
                "response_format", Map.of("type", "json_schema", "schema", schema),
                "messages", List.of(Map.of("role", "user", "content", content)));
        try {
            return send(json.writeValueAsBytes(payload));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted", e);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    String choose(List<String> allowed, String state) throws IOException, InterruptedException {
        String rule = allowed.contains("RAG")
                ? "已有视觉归因，尚未检索。请选 RAG 检索有出处的建议，只有来源未知时才选 END。"
                : "证据不足且可补帧优先 SAMPLE，已补帧优先 VERIFY，已有来源优先 RAG，"
                + "证据冲突或无法继续选 END。只输出动作。";
        var prompt = "选择一个复盘动作。" + rule + "状态：" + state;
        var schema = Map.of("type", "object", "properties", Map.of("action",
                Map.of("type", "string", "enum", allowed)), "required", List.of("action"),
                "additionalProperties", false);
        var payload = Map.of("model", "local-vision", "temperature", 0, "max_tokens", 24,
                "response_format", Map.of("type", "json_schema", "schema", schema),
                "messages", List.of(Map.of("role", "user", "content", prompt)));
        var answer = send(json.writeValueAsBytes(payload), false).aiMessage().text();
        var node = json.reader().with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(answer);
        if (node.size() != 1 || !node.path("action").isTextual()) throw new IOException("Invalid action");
        return node.get("action").textValue();
    }

    private ChatResponse send(byte[] body) throws IOException, InterruptedException {
        return send(body, true);
    }

    private ChatResponse send(byte[] body, boolean retry) throws IOException, InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        for (int attempt = 1; ; attempt++) {
            long left = deadline - System.nanoTime();
            if (left <= 0) throw new HttpTimeoutException("Model timeout");
            var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofNanos(left))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
            int status = response.statusCode();
            LOG.info("local-vision attempt={} status={}", attempt, status);
            if (retry && attempt == 1 && (status == 429 || status == 503) && deadline - System.nanoTime() > 250_000_000L) {
                Thread.sleep(250);
                continue;
            }
            if (status != 200) throw new IOException("Local model unavailable");
            var choice = json.readTree(response.body()).at("/choices/0");
            if (!"stop".equals(choice.path("finish_reason").asText())) throw new IOException("Incomplete answer");
            String text = choice.at("/message/content").textValue();
            if (text == null || text.isBlank()) throw new IOException("Empty answer");
            return ChatResponse.builder().aiMessage(AiMessage.from(text)).finishReason(FinishReason.STOP).build();
        }
    }
}
