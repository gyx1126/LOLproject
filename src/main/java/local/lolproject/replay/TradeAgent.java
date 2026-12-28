package local.lolproject.replay;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
class TradeAgent {
    record Context(String patch, String hero, String opponent, String lane) {}
    record Example(Context context, String source, String timestamp, String action) {}
    record Report(TradeReview review, String hint, String status, Example example) {}

    private final Path file;
    private final ObjectMapper mapper;

    TradeAgent(@Value("${replay.cases:data/expert-cases.json}") String path, ObjectMapper mapper) {
        file = Path.of(path);
        this.mapper = mapper;
    }

    Report analyze(TradeReview review, Context context) {
        String hint = switch (review.healthChange()) {
            case FILL_DROP -> "血条比例下降，请核对是否受击或生命上限发生变化。";
            case LOWER_BAND -> "血量档位下降，回看撤退时是否仍在承受小兵攻击。";
            case HIGHER_BAND -> "血量档位上升，回看期间是否有治疗或回复。";
            case SAME_BAND -> "前后同档，回看交战中血量最低的时刻。";
            case UNKNOWN -> "请核对两帧是否选中同一英雄且血条清晰。";
        };
        if (context.patch().isBlank() || context.hero().isBlank() || context.opponent().isBlank()
                || !Set.of("己方塔前", "线中央", "敌方塔前").contains(context.lane())) {
            return new Report(review, hint, "补全版本、双方英雄和换血前兵线位置后可检索案例。", null);
        }
        try {
            Example match = Files.notExists(file) ? null : find(context, mapper.readValue(file.toFile(), Example[].class));
            if (match == null) {
                try (var stream = TradeAgent.class.getResourceAsStream("/expert-cases.json")) {
                    if (stream == null) throw new IOException("Missing bundled cases");
                    match = find(context, mapper.readValue(stream, Example[].class));
                }
            }
            String status = match == null ? "没有符合条件的案例。" : "版本、双方英雄和兵线位置一致。";
            return new Report(review, hint, status, match);
        } catch (IOException invalidFile) {
            return new Report(review, hint, "案例库读取失败，请检查本机 JSON 文件。", null);
        }
    }

    private Example find(Context context, Example[] examples) throws IOException {
        if (examples == null) throw new IOException("Expected an array of examples");
        for (Example example : examples) {
            if (example != null && context.equals(example.context())
                    && example.source() != null && !example.source().isBlank()
                    && example.timestamp() != null && example.timestamp().matches("[0-9]+:[0-5][0-9]")
                    && example.action() != null && !example.action().isBlank()) {
                return example;
            }
        }
        return null;
    }
}
