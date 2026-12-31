package local.lolproject.replay;

import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import javax.imageio.ImageIO;

import local.lolproject.replay.vision.HealthFill;
import local.lolproject.replay.vision.OverheadBar;
import local.lolproject.replay.vision.PlayerField;
import local.lolproject.replay.vision.PracticeScene;
import local.lolproject.replay.vision.ReplayVision;
import local.lolproject.replay.vision.TowerScene;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
class DamageAnalysis {
    enum Origin { RULE, MODEL, UNAVAILABLE }
    record Result(String cause, String detail, List<Long> times, List<ReplayVision.Health> health,
                  List<HealthFill> fills, Long contactMs, Origin origin) {
        Result(String cause, String detail, List<Long> times, List<ReplayVision.Health> health,
               List<HealthFill> fills, Long contactMs) {
            this(cause, detail, times, health, fills, contactMs, Origin.RULE);
        }

        Result from(Origin source) {
            return new Result(cause, detail, times, health, fills, contactMs, source);
        }
    }
    private final Semaphore slot = new Semaphore(1);
    private final ReplayFiles files;
    private final FrameJobs jobs;
    private final FfmpegFrameExtractor extractor;
    private final LocalDamageModel model;
    private final ReplayVision vision = new ReplayVision();

    DamageAnalysis(ReplayFiles files, FrameJobs jobs, FfmpegFrameExtractor extractor, LocalDamageModel model) {
        this.files = files;
        this.jobs = jobs;
        this.extractor = extractor;
        this.model = model;
    }

    Result analyze(UUID replayId, UUID before, UUID after, TradeReview review) {
        long start = review.before().atMs();
        long span = review.after().atMs() - start;
        if (!review.hasDrop()) {
            return unknown("两端未确认血条下降。", List.of());
        }
        if (span < 400 || span > 10000) {
            return unknown("请把前后标记调整到相隔 0.4 至 10 秒的掉血区间。", List.of());
        }
        if (!slot.tryAcquire()) return unknown("本机正在分析其他片段，请稍后重试。", List.of()).from(Origin.UNAVAILABLE);
        var evidence = new ArrayList<TradeReview.Evidence>();
        var frames = new ArrayList<byte[]>();
        var scenes = new ArrayList<TowerScene>();
        boolean inferring = false;
        try {
            var path = files.require(replayId);
            var initial = review.before().observation().fill();
            boolean cropped = initial != null && initial.width() == 80;
            var practice = new ArrayList<PracticeScene>();
            boolean player = initial != null && initial.width() == 470 && span >= 1200 && span <= 1600;
            int intervals = player || (cropped && span <= 1600) ? 8 : 4;
            for (int i = 0; i <= intervals; i++) {
                long time = start + span * i / intervals;
                byte[] png = i == 0 ? jobs.result(before) : i == intervals ? jobs.result(after)
                        : extractor.extract(path, time);
                var image = ImageIO.read(new ByteArrayInputStream(png));
                if (image == null) throw new IOException("Unreadable frame");
                if (cropped) {
                    var bar = OverheadBar.find(image);
                    evidence.add(new TradeReview.Evidence(time, vision.croppedObservation(bar)));
                    practice.add(PracticeScene.inspect(image, bar));
                    continue;
                }
                var observation = vision.inspect(image);
                evidence.add(new TradeReview.Evidence(time, observation));
                if (player) {
                    practice.add(PlayerField.inspect(image));
                    if (i % 2 != 0) continue;
                }
                var previous = scenes.isEmpty() ? null : scenes.getLast().target();
                scenes.add(TowerScene.inspect(image, observation.fill(), previous));
                frames.add(preview(image));
            }
            var sequence = new DamageEvidence(evidence);
            if (cropped) return PracticeDamage.classify(practice, sequence);
            if (player) {
                if (MinionSequence.repeated(sequence)) {
                    return MinionRefinement.analyze(practice, sequence, time -> {
                        var extra = ImageIO.read(new ByteArrayInputStream(extractor.extract(path, time)));
                        if (extra == null) throw new IOException("Unreadable minion frame");
                        return new MinionRefinement.Sample(vision.inspect(extra), PlayerField.inspect(extra));
                    });
                }
                // The model expects five images. Keep hit indices aligned with their original times.
                sequence = new DamageEvidence(List.of(evidence.get(0), evidence.get(2), evidence.get(4),
                        evidence.get(6), evidence.get(8)));
            }
            var hit = TowerTrack.find(scenes, sequence, time -> {
                var extra = ImageIO.read(new ByteArrayInputStream(extractor.extract(path, time)));
                if (extra == null) throw new IOException("Unreadable extra frame");
                return TowerScene.inspect(extra, vision.inspect(extra).fill());
            });
            if (hit.isPresent()) {
                var shot = hit.get();
                return sequence.result("疑似防御塔攻击", "弹道从塔身上方向目标靠近并消失，第 "
                        + (shot.dropIndex() + 1) + " 帧确认血条下降。请回看核实。", shot.contactMs());
            }
            inferring = true;
            return classify(frames, sequence);
        } catch (IOException | ResponseStatusException failure) {
            return new DamageEvidence(evidence).result("未知", inferring
                    ? "模型不可用或输出无效，请检查 start-model.cmd。" : "补帧未完成，请等抽帧结束后重试。").from(Origin.UNAVAILABLE);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return new DamageEvidence(evidence).result("未知", "分析已中断。").from(Origin.UNAVAILABLE);
        } finally {
            slot.release();
        }
    }

    Result classify(List<byte[]> frames, DamageEvidence evidence) throws IOException, InterruptedException {
        if (!evidence.hasDrop()) {
            return evidence.result("未知", "相邻画面没有可核实的血条下降，已跳过模型。请回看并调整标记。");
        }
        return evaluate(model.classify(frames), evidence).from(Origin.MODEL);
    }

    static Result evaluate(LocalDamageModel.Finding finding, DamageEvidence evidence) {
        int index = finding.hitFrame() - 1;
        if (!finding.sameTarget() || !finding.clearHit() || finding.mixed()
                || finding.source() == LocalDamageModel.Source.UNKNOWN) {
            return evidence.result("未知", "未能确认同一英雄受到单一来源的清晰命中。");
        }
        if (!evidence.dropsAt(index)) {
            return evidence.result("未知", "命中附近缺少相邻血条下降证据。");
        }
        if (finding.source() == LocalDamageModel.Source.MINION
                && evidence.frames().get(index).observation().wave() != ReplayVision.Wave.BOTH) {
            return evidence.result("未知", "无法核对命中时双方小兵的位置。");
        }
        String cause = switch (finding.source()) {
            case CHAMPION -> "英雄攻击或技能";
            case MINION -> "小兵攻击";
            case TURRET -> "防御塔攻击";
            case UNKNOWN -> "未知";
        };
        return evidence.result("疑似" + cause, "模型在第 " + finding.hitFrame()
                + " 帧提示命中，前后血条下降。请回看确认。");
    }

    private static Result unknown(String detail, List<Long> times) {
        return new Result("未知", detail, times, List.of(), List.of(), null);
    }

    private static byte[] preview(BufferedImage image) throws IOException {
        var small = new BufferedImage(672, 420, BufferedImage.TYPE_INT_RGB);
        var graphics = small.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(image, 0, 0, 672, 420, null);
        } finally {
            graphics.dispose();
        }
        var output = new ByteArrayOutputStream();
        ImageIO.write(small, "jpg", output);
        return output.toByteArray();
    }
}
