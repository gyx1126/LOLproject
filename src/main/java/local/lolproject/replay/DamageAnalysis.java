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

import local.lolproject.replay.vision.ReplayVision;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
class DamageAnalysis {
    record Result(String cause, String detail, List<Long> times) {}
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
        if (review.healthChange() != TradeReview.HealthChange.LOWER_BAND) {
            return unknown("两端未确认血量降档。", List.of());
        }
        if (span < 400 || span > 10000) {
            return unknown("请把前后标记调整到相隔 0.4 至 10 秒的掉血区间。", List.of());
        }
        if (!slot.tryAcquire()) return unknown("本机正在分析其他片段，请稍后重试。", List.of());
        var times = new ArrayList<Long>();
        var evidence = new ArrayList<TradeReview.Evidence>();
        var frames = new ArrayList<byte[]>();
        try {
            var path = files.require(replayId);
            for (int i = 0; i < 5; i++) {
                long time = start + span * i / 4;
                byte[] png = switch (i) {
                    case 0 -> jobs.result(before);
                    case 4 -> jobs.result(after);
                    default -> extractor.extract(path, time);
                };
                var image = ImageIO.read(new ByteArrayInputStream(png));
                if (image == null) throw new IOException("Unreadable frame");
                evidence.add(new TradeReview.Evidence(time, vision.inspect(image)));
                frames.add(preview(image));
                times.add(time);
            }
            return evaluate(model.classify(frames), evidence);
        } catch (IOException | ResponseStatusException failure) {
            return unknown(frames.size() == 5 ? "模型不可用或输出无效，请检查 start-model.cmd。"
                    : "补帧未完成，请等抽帧结束后重试。", times);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return unknown("分析已中断。", times);
        } finally {
            slot.release();
        }
    }

    static Result evaluate(LocalDamageModel.Finding finding, List<TradeReview.Evidence> evidence) {
        var times = evidence.stream().map(TradeReview.Evidence::atMs).toList();
        int index = finding.hitFrame() - 1;
        if (!finding.sameTarget() || !finding.clearHit() || finding.mixed()
                || finding.source() == LocalDamageModel.Source.UNKNOWN || index < 1 || index >= evidence.size()) {
            return unknown("未能确认同一英雄受到单一来源的清晰命中。", times);
        }
        var pair = TradeReview.compare(evidence.get(index - 1), evidence.get(index));
        if (pair.healthChange() != TradeReview.HealthChange.LOWER_BAND) {
            return unknown("命中附近缺少相邻血量降档证据。", times);
        }
        if (finding.source() == LocalDamageModel.Source.MINION
                && pair.after().observation().wave() != ReplayVision.Wave.BOTH) {
            return unknown("无法核对命中时双方小兵的位置。", times);
        }
        String cause = switch (finding.source()) {
            case CHAMPION -> "英雄攻击或技能";
            case MINION -> "小兵攻击";
            case TURRET -> "防御塔攻击";
            case UNKNOWN -> "未知";
        };
        return new Result("疑似" + cause, "模型在第 " + finding.hitFrame()
                + " 帧提示命中，前后血量降档。请回看确认。", times);
    }

    private static Result unknown(String detail, List<Long> times) {
        return new Result("未知", detail, times);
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
