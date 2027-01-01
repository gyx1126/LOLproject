package local.lolproject.replay;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.data.message.*;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.output.FinishReason;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

@Component
class LocalDamageModel implements DamageModel {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(LocalDamageModel.class);
    private final ObjectMapper json;
    private final ChatModel chat;
    private final String prompt;

    LocalDamageModel(ObjectMapper json, ChatModel chat) {
        this.json = json;
        this.chat = chat;
        try {
            prompt = new ClassPathResource("prompts/damage.txt").getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public Finding classify(List<byte[]> frames) throws IOException, InterruptedException {
        if (frames.size() != 5) throw new IOException("Expected five frames");
        var content = new ArrayList<Content>();
        for (byte[] frame : frames) {
            content.add(ImageContent.from(Base64.getEncoder().encodeToString(frame), "image/jpeg"));
        }
        content.add(TextContent.from(prompt));
        long start = System.nanoTime();
        boolean valid = false;
        try {
            var answer = chat.chat(UserMessage.from(content));
            if (answer.finishReason() != FinishReason.STOP) throw new IOException("Incomplete answer");
            var result = parse(answer.aiMessage().text());
            valid = true;
            return result;
        } catch (RuntimeException e) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            throw new IOException("Local inference failed", e);
        } finally {
            LOG.info("damage inference valid={} elapsedMs={}", valid, (System.nanoTime() - start) / 1_000_000);
        }
    }

    Finding parse(String answer) throws IOException {
        if (answer == null) throw new IOException("Missing answer");
        var data = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(answer);
        if (data == null || data.size() != 5 || !data.path("source").isTextual() || !data.path("hitFrame").isInt()
                || !data.path("sameTarget").isBoolean() || !data.path("clearHit").isBoolean()
                || !data.path("mixed").isBoolean()) throw new IOException("Invalid model answer");
        int index = data.path("hitFrame").intValue();
        if (index < 0 || index > 5) throw new IOException("Invalid hit frame");
        return json.treeToValue(data, Finding.class);
    }
}
