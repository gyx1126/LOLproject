package local.lolproject.replay;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class TradeAgentTests {
    @Test
    void matchesOnlyComparableCasesAndKeepsEvidenceOnFailure(@TempDir Path directory) throws Exception {
        var file = directory.resolve("cases.json");
        var mapper = new ObjectMapper();
        var agent = new TradeAgent(file.toString(), mapper);
        var context = new TradeAgent.Context("1", "A", "B", "线中央");
        var review = new TradeReview(new TradeReview.Evidence(1, null), new TradeReview.Evidence(2, null),
                TradeReview.HealthChange.UNKNOWN);
        assertThat(agent.analyze(review, context).status()).contains("没有符合");
        var matchup = new TradeAgent.Context("26.12", "沃利贝尔", "德莱厄斯", "线中央");
        var bundled = agent.analyze(review, matchup).example();
        assertThat(bundled.source()).isEqualTo("https://www.youtube.com/watch?v=1CeMTXdm-ZE");
        assertThat(bundled.timestamp()).isEqualTo("00:15");
        assertThat(bundled.action()).contains("拉开");
        var custom = new TradeAgent.Example(matchup, "本地", "01:23", "自定义");
        mapper.writeValue(file.toFile(), List.of(custom));
        assertThat(agent.analyze(review, matchup).example()).isEqualTo(custom);
        Files.writeString(file, "{");
        var failure = agent.analyze(review, context);
        assertThat(failure.review()).isSameAs(review);
        assertThat(failure.status()).contains("读取失败");
        var example = new TradeAgent.Example(context, "测试", "00:12", "后撤");
        mapper.writeValue(file.toFile(), List.of(new TradeAgent.Example(context, "", "00:99", "错误"), example));
        assertThat(agent.analyze(review, context).example()).isEqualTo(example);
        assertThat(agent.analyze(review, matchup).example()).isEqualTo(bundled);
        for (var other : List.of(new TradeAgent.Context("2", "A", "B", "线中央"),
                new TradeAgent.Context("1", "C", "B", "线中央"),
                new TradeAgent.Context("1", "A", "C", "线中央"),
                new TradeAgent.Context("1", "A", "B", "己方塔前"),
                new TradeAgent.Context("1", "A", "B", ""))) {
            var result = agent.analyze(review, other);
            assertThat(result.example()).isNull();
            assertThat(result.review()).isSameAs(review);
        }
    }
}
