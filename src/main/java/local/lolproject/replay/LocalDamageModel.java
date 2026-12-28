package local.lolproject.replay;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

@Component
class LocalDamageModel {
    enum Source { CHAMPION, MINION, TURRET, UNKNOWN }
    record Finding(Source source, int hitFrame, boolean sameTarget, boolean clearHit, boolean mixed) {}

    private static final String PROMPT = """
            按顺序看五张英雄联盟截图。判断画面中被观察英雄的掉血来源。
            玩家视角追踪底部面板英雄，回放追踪左下角选中英雄。无法对应英雄时 sameTarget=false。
            仅当可见攻击从明确来源命中该英雄时 clearHit=true。附近有敌人、小兵、塔或特效都不能证明命中。
            hitFrame 填命中画面编号 1 到 5，无证据填 0。多个可能来源填 mixed=true。
            source 仅填 CHAMPION、MINION、TURRET 或 UNKNOWN。有歧义时填 UNKNOWN。
            """;
    private final ObjectMapper json;
    private final HttpClient client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
            .connectTimeout(Duration.ofSeconds(3)).build();

    LocalDamageModel(ObjectMapper json) {
        this.json = json;
    }

    Finding classify(List<byte[]> frames) throws IOException, InterruptedException {
        var content = new ArrayList<Map<String, ?>>();
        for (byte[] frame : frames) {
            String url = "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(frame);
            content.add(Map.of("type", "image_url", "image_url", Map.of("url", url)));
        }
        content.add(Map.of("type", "text", "text", PROMPT));
        var flag = Map.of("type", "boolean");
        var properties = Map.of("source", Map.of("type", "string", "enum", Source.values()),
                "hitFrame", Map.of("type", "integer"), "sameTarget", flag, "clearHit", flag, "mixed", flag);
        var schema = Map.of("type", "object", "properties", properties, "required", properties.keySet(),
                "additionalProperties", false);
        var payload = Map.of("model", "local-vision", "temperature", 0, "max_tokens", 128,
                "response_format", Map.of("type", "json_schema", "schema", schema),
                "messages", List.of(Map.of("role", "user", "content", content)));
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:18081/v1/chat/completions"))
                .timeout(Duration.ofSeconds(120)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(payload))).build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() != 200) throw new IOException("Model unavailable");
        return parse(json.readTree(response.body()));
    }

    Finding parse(JsonNode response) throws IOException {
        var choice = response.at("/choices/0");
        if (!"stop".equals(choice.path("finish_reason").asText())) throw new IOException("Incomplete answer");
        var data = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .readTree(choice.at("/message/content").asText());
        if (data == null || !data.path("source").isTextual() || !data.path("hitFrame").isInt()
                || !data.path("sameTarget").isBoolean() || !data.path("clearHit").isBoolean()
                || !data.path("mixed").isBoolean()) throw new IOException("Invalid model answer");
        return json.treeToValue(data, Finding.class);
    }
}
