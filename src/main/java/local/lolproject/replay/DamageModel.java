package local.lolproject.replay;

import java.io.IOException;
import java.util.List;

interface DamageModel {
    enum Source { CHAMPION, MINION, TURRET, UNKNOWN }
    record Finding(Source source, int hitFrame, boolean sameTarget, boolean clearHit, boolean mixed) {}

    Finding classify(List<byte[]> frames) throws IOException, InterruptedException;
}
