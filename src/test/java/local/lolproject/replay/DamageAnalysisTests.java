package local.lolproject.replay;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import local.lolproject.replay.LocalDamageModel.Finding;
import local.lolproject.replay.LocalDamageModel.Source;
import local.lolproject.replay.vision.ReplayVision;
import local.lolproject.replay.vision.HealthFill;
import local.lolproject.replay.vision.ReplayVision.Health;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DamageAnalysisTests {
    @Test
    void validatesSameBandHitAtItsActualFrame() {
        var start = measured(0, 440, 441);
        var next = measured(200, 434, 438);
        var hit = measured(400, 425, 430);
        assertThat(TradeReview.compare(start, next).hasDrop()).isFalse();
        assertThat(TradeReview.compare(next, hit).healthChange()).isEqualTo(TradeReview.HealthChange.FILL_DROP);
        assertThat(TradeReview.compare(hit, start).hasDrop()).isFalse();
        var evidence = new DamageEvidence(List.of(start, next, hit));
        assertThat(evidence.hasDrop()).isTrue();
        assertThat(DamageAnalysis.evaluate(new Finding(Source.TURRET, 2, true, true, false), evidence)
                .cause()).isEqualTo("未知");
        var result = DamageAnalysis.evaluate(new Finding(Source.TURRET, 3, true, true, false), evidence);
        assertThat(result.cause()).isEqualTo("疑似防御塔攻击");
        assertThat(result.fills()).containsExactly(start.observation().fill(), next.observation().fill(),
                hit.observation().fill());
    }

    private TradeReview.Evidence measured(long time, int min, int max) {
        return new TradeReview.Evidence(time, new ReplayVision.Observation(Health.HIGH,
                ReplayVision.Wave.UNKNOWN, ReplayVision.Camera.UNKNOWN, new HealthFill(min, max, 470)));
    }

    private final ObjectMapper mapper = new ObjectMapper();
    private final DamageEvidence frames = new DamageEvidence(List.of(frame(0, Health.HIGH), frame(1000, Health.MEDIUM),
            frame(2000, Health.UNKNOWN), frame(3000, Health.LOW), frame(4000, Health.LOW)));

    @Test
    void skipsInferenceAcrossUnreadableFramesAndKeepsTimeLabels() throws Exception {
        var model = mock(LocalDamageModel.class);
        var analysis = new DamageAnalysis(null, null, null, model);
        var gap = new DamageEvidence(List.of(frame(0, Health.HIGH), frame(500, Health.UNKNOWN), frame(1000, Health.LOW)));
        var result = analysis.classify(List.of(), gap);
        verifyNoInteractions(model);
        assertThat(result.cause()).isEqualTo("未知");
        assertThat(result.times()).containsExactly(0L, 500L, 1000L);
        assertThat(result.health()).containsExactly(Health.HIGH, Health.UNKNOWN, Health.LOW);
    }

    @Test
    void stillInvokesModelOnVerifiableAdjacentDrop() throws Exception {
        var model = mock(LocalDamageModel.class);
        var analysis = new DamageAnalysis(null, null, null, model);
        List<byte[]> images = List.of(new byte[1], new byte[1], new byte[1], new byte[1], new byte[1]);
        when(model.classify(images)).thenReturn(new Finding(Source.CHAMPION, 2, true, true, false));
        assertThat(analysis.classify(images, frames).cause()).isEqualTo("疑似英雄攻击或技能");
    }

    private static TradeReview.Evidence frame(long time, Health health) {
        return new TradeReview.Evidence(time, new ReplayVision.Observation(
                health, ReplayVision.Wave.UNKNOWN, ReplayVision.Camera.UNKNOWN));
    }

    @Test
    void requiresMatchingDamageAndPreservesReplayTimes() throws IOException {
        var finding = new Finding(Source.CHAMPION, 2, true, true, false);
        var parsed = parse(mapper.writeValueAsString(finding));
        var result = DamageAnalysis.evaluate(parsed, frames);
        assertThat(result.cause()).isEqualTo("疑似英雄攻击或技能");
        assertThat(result.times()).containsExactly(0L, 1000L, 2000L, 3000L, 4000L);
    }

    @Test
    void abstainsForMissingOrConflictingEvidence() {
        for (var finding : List.of(new Finding(Source.TURRET, 2, false, true, false),
                new Finding(Source.MINION, 2, true, true, false),
                new Finding(Source.CHAMPION, 2, true, false, false),
                new Finding(Source.UNKNOWN, 2, true, true, false),
                new Finding(Source.CHAMPION, 2, true, true, true),
                new Finding(Source.CHAMPION, 4, true, true, false),
                new Finding(Source.CHAMPION, 5, true, true, false),
                new Finding(Source.CHAMPION, 6, true, true, false))) {
            assertThat(DamageAnalysis.evaluate(finding, frames).cause()).isEqualTo("未知");
        }
    }

    @Test
    void rejectsMalformedOrUnrecognizedAnswers() {
        for (String answer : List.of("invalid", "{}", """
                {"source":"OTHER","hitFrame":2,"clearHit":true,"sameTarget":true,"mixed":false}
                """, """
                {"source":"TURRET","hitFrame":2,"clearHit":true,"sameTarget":true}
                """)) {
            assertThatThrownBy(() -> parse(answer)).isInstanceOf(IOException.class);
        }
    }

    private Finding parse(String answer) throws IOException {
        var choice = Map.of("finish_reason", "stop", "message", Map.of("content", answer));
        return new LocalDamageModel(mapper).parse(mapper.valueToTree(Map.of("choices", List.of(choice))));
    }
}
