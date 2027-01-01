package local.lolproject.replay;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.image.BufferedImage;
import java.util.*;
import java.util.stream.IntStream;
import local.lolproject.replay.MatchScanner.Window;
import local.lolproject.replay.TradeReview.Evidence;
import local.lolproject.replay.vision.HealthFill;
import local.lolproject.replay.vision.ReplayVision;
import local.lolproject.replay.vision.ReplayVision.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MatchEventsTests {
    private static Evidence frame(long at, int hp) {
        return new Evidence(at, new Observation(Health.UNKNOWN, Wave.UNKNOWN, Camera.UNKNOWN,
                hp < 0 ? null : new HealthFill(hp, hp, 470)));
    }

    private static Window window(long at, int hp) {
        return new Window(frame(at, 460), frame(at + 4000, hp));
    }

    @Test void mergeAdjacentLossesOnlyAndKeepLargestInterval() {
        var first = window(0, 440);
        var second = new Window(first.after(), frame(8000, 300));
        var third = new Window(second.after(), frame(12000, 280));
        var fourth = new Window(third.after(), frame(16000, 200));
        var events = MatchEvents.merge(List.of(first, second, third, fourth, window(20000, 360)));
        assertEquals(3, events.size());
        assertEquals(second, events.getFirst().peak());
        assertEquals(180.0 / 470, events.getFirst().loss(), 1e-8);
    }

    @Test void reserveTimeCoverageThenFillRemainingSlotsBySeverity() {
        var windows = new ArrayList<>(IntStream.range(0, 16).mapToObj(i -> window(i * 5000L, 40 + i)).toList());
        var late = window(2200000, 400);
        windows.add(late);
        var events = MatchEvents.merge(windows);
        var selected = MatchEvents.select(events, 2400000);
        assertEquals(12, selected.size());
        assertTrue(selected.contains(late));
        assertTrue(selected.contains(windows.getFirst()));
        assertFalse(selected.contains(windows.get(15)));
        assertEquals(1, MatchEvents.select(events.subList(0, 1), 2400000).size());
    }

    @Test void requireDenseSupportWithoutCrossingUnknownOrMissingFrames() {
        var coarse = window(0, 230);
        var dense = List.of(frame(400, 450), frame(800, 440), frame(1200, 410), frame(1600, 230));
        var best = MatchEvents.locate(coarse, dense).orElseThrow();
        assertEquals(0, best.before().atMs());
        assertEquals(1600, best.after().atMs());
        assertTrue(MatchEvents.locate(coarse, List.of(frame(400, 450), frame(800, -1),
                frame(1200, 350), frame(1600, 230))).isEmpty());
        assertTrue(MatchEvents.locate(coarse, List.of(frame(1400, 300))).isEmpty());
    }

    @Test void failedRefinementDoesNotCreateAReport() throws Exception {
        var hud = mock(HudSampler.class);
        var workflow = mock(ReviewWorkflow.class);
        var tools = mock(ReviewTools.class);
        var id = UUID.randomUUID();
        when(hud.coarse(eq(id), anyLong(), any())).thenReturn(List.of(frame(0, 440), frame(4000, 300), frame(8000, 260)));
        var result = new MatchScanner(tools, workflow, hud).scan(id, 80000, null, "", p -> {});
        assertEquals(2, result.rawDrops());
        assertEquals(1, result.candidates());
        assertEquals(1, result.planned());
        assertEquals("未知", result.segments().getFirst().cause());
        assertNull(result.segments().getFirst().reportId());
        verifyNoInteractions(workflow, tools);
    }

    @Test void oldSummaryStillLoads() throws Exception {
        var old = new ObjectMapper().readValue("""
            {"sampled":57,"total":57,"unreadable":10,"candidates":21,"segments":[]}
            """, MatchScanner.Progress.class);
        assertEquals(21, old.candidates());
        assertFalse(old.adaptive());
    }

    @Test void stripUsesSameHealthMeasurementAsFullPlayerFrame() {
        var vision = new ReplayVision();
        var image = new BufferedImage(2880, 1800, BufferedImage.TYPE_INT_RGB);
        var strip = image.getSubimage(1124, 1744, 470, 28);
        assertNull(vision.playerStrip(strip).fill());
        for (int x = 0; x < 470; x++) {
            strip.setRGB(x, 26, 0x0000ff);
            if (x < 350) for (int y = 1; y <= 15; y++) strip.setRGB(x, y, 0x00ff00);
        }
        assertEquals(new HealthFill(350, 350, 470), vision.playerStrip(strip).fill());
        assertEquals(vision.inspect(image).fill(), vision.playerStrip(strip).fill());
        assertNull(vision.playerStrip(image).fill());
    }
}
