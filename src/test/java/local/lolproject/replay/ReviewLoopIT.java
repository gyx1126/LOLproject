package local.lolproject.replay;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.*;
import local.lolproject.replay.video.VideoFrames;
import local.lolproject.replay.vision.ReplayVision;
import org.junit.jupiter.api.Test;
import static local.lolproject.replay.DamageDataset.*;
import static org.junit.jupiter.api.Assertions.*;

// The first stage is identical. Replay saved evidence so visual inference cannot drift between arms.
class ReviewLoopIT {
    @Test void paired() throws Exception {
        var json = new ObjectMapper();
        var knowledge = new GameKnowledge(new KnowledgeIndex(json));
        var planner = new LocalVisionChat(json);
        var ctx = new TradeAgent.Context("", "", "", "");
        var fixed = new SourceMetrics();
        var looped = new SourceMetrics();
        var decoder = new FfmpegFrameExtractor("");
        var sources = new HashMap<UUID, Path>();
        var frames = new LoopFrames(new VideoFrames(sources::get, decoder), new ReplayVision());
        var loop = new ReviewLoop(planner, frames, knowledge);
        for (String group : List.of("playerHud","controls","practice","damage-set")) {
            Path dir = Path.of("data",group.equals("playerHud") ? "player" : group);
            var labels = parse(Files.readAllLines(dir.resolve("labels.csv")));
            var files = group.equals("damage-set") ? List.of(System.getProperty("videoA"), System.getProperty("videoB"))
                    : Files.readAllLines(dir.resolve("videos.txt"));
            var input = Path.of(System.getProperty("loop.input","data/source-qa/after"),group+".json");
            var data = json.readTree(input.toFile());
            var windows = json.treeToValue(data.get("windows"), DamageBenchmark.Window[].class);
            var predictions = json.treeToValue(data.get("predictions"), Prediction[].class);
            assertEquals(labels.size(), windows.length);
            long fixedNs = 0, loopNs = 0;
            var results = new ArrayList<Prediction>();
            for (int i=0; i<windows.length; i++) {
                var s = labels.get(i);
                var w = windows[i];
                assertEquals(s, predictions[i].sample());
                assertEquals(s.video(), w.video());
                assertEquals(s.startMs(), w.review().before().atMs());
                assertEquals(s.endMs(), w.review().after().atMs());
                assertEquals(predictions[i].cause(), w.result().cause());
                int n = s.video().startsWith("P") ? Integer.parseInt(s.video().substring(1))-1 : s.video().charAt(0)-'A';
                Path file = Path.of(files.get(n)).toRealPath();
                UUID replay = UUID.randomUUID();
                sources.put(replay,file);
                fixed.add(file.toString(),predictions[i]);
                var result = w.result();
                if (w.review().hasDrop()) {
                    if (!"未知".equals(result.cause())) knowledge.advise(ctx,result,null); // warm local index
                    long start = System.nanoTime();
                    knowledge.advise(ctx,result,null);
                    fixedNs += System.nanoTime()-start;
                    start = System.nanoTime();
                    var out = loop.run(replay,w.review(),result,ctx,null,"",15000);
                    if (out.advice()==null) knowledge.advise(ctx,result,null);
                    loopNs += System.nanoTime()-start;
                    System.out.println(group+" "+i+" "+out.trace());
                    result = out.damage();
                }
                var p = new Prediction(s,result.cause(),result.detail(),predictions[i].modelCalled());
                looped.add(file.toString(),p);
                results.add(p);
            }
            System.out.println("PAIR "+group+" sharedMs="+data.get("elapsedMs")+" fixedMs="+fixedNs/1000000
                    +" loopMs="+loopNs/1000000+" "+measure(List.of(predictions))+" -> "+measure(results));
        }
        System.out.println("FIXED "+fixed.summary());
        System.out.println("LOOP "+looped.summary());
        assertEquals(0,looped.summary().controls().falseAlarms());
    }
}
