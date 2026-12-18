package local.lolproject.replay.vision;

import java.util.ArrayList;
import java.util.List;

import static local.lolproject.replay.vision.ReplayPixels.blue;
import static local.lolproject.replay.vision.ReplayPixels.green;
import static local.lolproject.replay.vision.ReplayPixels.red;

final class MinionWaveDetector {
    ReplayVision.Wave detect(ReplayPixels image) {
        List<Bar> reds = new ArrayList<>();
        List<Bar> blues = new ArrayList<>();
        boolean redVisible = false;
        boolean blueVisible = false;
        for (int y = 76; y < 644; y++) {
            redVisible = redVisible || scanRow(image, y, true, reds);
            blueVisible = blueVisible || scanRow(image, y, false, blues);
            if (redVisible && blueVisible) return ReplayVision.Wave.BOTH;
        }
        if (redVisible) return ReplayVision.Wave.RED_VISIBLE;
        if (blueVisible) return ReplayVision.Wave.BLUE_VISIBLE;
        return ReplayVision.Wave.UNKNOWN;
    }

    private boolean scanRow(ReplayPixels image, int y, boolean redTeam, List<Bar> bars) {
        // Leave out side panels and chat so their colored UI marks cannot count as units.
        int from = y >= 350 ? 390 : 106;
        int to = y >= 540 ? 970 : 1055;
        int first = -1;
        int last = -1;
        int hits = 0;
        for (int x = from; x <= to; x++) {
            if (!matchesContrast(image, x, y, redTeam)) continue;
            if (first != -1 && x - last > 3) {
                if (remember(bars, first, last, y, hits)) return true;
                first = -1;
                hits = 0;
            }
            if (first == -1) first = x;
            last = x;
            hits++;
        }
        return remember(bars, first, last, y, hits);
    }

    private boolean matchesContrast(ReplayPixels image, int x, int y, boolean redTeam) {
        int mid = image.get(x, y);
        boolean color = redTeam
                ? red(mid) > 110 && red(mid) - green(mid) > 28 && red(mid) - blue(mid) > 23
                : blue(mid) > 115 && blue(mid) - red(mid) > 54 && green(mid) - red(mid) > 30;
        if (!color) return false;
        int luminance = light(mid);
        int above = Math.min(light(image.get(x, y - 1)), light(image.get(x, y - 2)));
        int below = Math.min(light(image.get(x, y + 1)), light(image.get(x, y + 2)));
        return luminance - above >= 192 && luminance - below >= 192;
    }

    private int light(int pixel) {
        return 2 * red(pixel) + 5 * green(pixel) + blue(pixel);
    }

    private boolean remember(List<Bar> bars, int first, int last, int y, int hits) {
        int width = last - first + 1;
        if (first < 0 || width < 25 || width > 43 || hits * 5 < width * 4) return false;
        int center = (first + last) / 2;
        if (bars.stream().anyMatch(bar -> Math.abs(bar.x() - center) < 18 && Math.abs(bar.y() - y) < 8)) return false;
        if (bars.stream().anyMatch(bar -> Math.abs(bar.x() - center) <= 145 && Math.abs(bar.y() - y) <= 125)) return true;
        bars.add(new Bar(center, y));
        return false;
    }

    private record Bar(int x, int y) {}
}
