package local.lolproject.replay;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;

final class DamageDataset {
    enum Label { AUTO, SKILL, MINION, TURRET, MIXED, UNKNOWN, NONE }
    record Sample(String video, long startMs, long endMs, long hitMs, Label label, String evidence) {}
    record Prediction(Sample sample, String cause, String detail, boolean modelCalled) {}
    enum Verdict { CORRECT, WRONG, UNKNOWN, UNSCORED }

    record Controls(int noHit, int falseAlarms, int unclear, int attributed) {}

    static Controls controls(List<Prediction> predictions) {
        int noHit = 0, falseAlarms = 0, unclear = 0, attributed = 0;
        for (var p : predictions) {
            if (p.sample.label == Label.NONE) {
                noHit++;
                if (!"未知".equals(p.cause)) falseAlarms++;
            } else if (p.sample.label == Label.UNKNOWN) {
                unclear++;
                if (!"未知".equals(p.cause)) attributed++;
            }
        }
        return new Controls(noHit, falseAlarms, unclear, attributed);
    }

    static List<Sample> parse(List<String> lines) {
        if (lines.size() < 2 || !lines.getFirst().equals("video,startMs,endMs,hitMs,label,evidence")) {
            throw new IllegalArgumentException("缺少表头或样本");
        }
        var windows = new HashSet<String>();
        return lines.stream().skip(1).map(line -> {
            var f = line.split(",", 6);
            if (f.length != 6 || !f[0].matches("[AB]|P[1-9][0-9]{0,3}") || f[5].isBlank()) {
                throw new IllegalArgumentException("请提供录像编号、时间、来源与证据");
            }
            var s = new Sample(f[0], Long.parseLong(f[1]), Long.parseLong(f[2]), Long.parseLong(f[3]),
                    Label.valueOf(f[4]), f[5]);
            long span = s.endMs - s.startMs;
            if (s.startMs < 0 || span < 400 || span > 10000 || s.hitMs < s.startMs || s.hitMs > s.endMs
                    || !windows.add(s.video + ":" + s.startMs + ":" + s.endMs)) {
                throw new IllegalArgumentException("时间越界或区间重复 " + line);
            }
            return s;
        }).toList();
    }

    static Verdict score(Label truth, String cause) {
        if (truth == Label.UNKNOWN || truth == Label.NONE) return Verdict.UNSCORED;
        return switch (cause) {
            case "未知" -> Verdict.UNKNOWN;
            case "疑似英雄攻击或技能" -> truth == Label.AUTO || truth == Label.SKILL
                    ? Verdict.UNKNOWN : Verdict.WRONG;
            case "疑似小兵攻击" -> truth == Label.MINION ? Verdict.CORRECT : Verdict.WRONG;
            case "疑似防御塔攻击" -> truth == Label.TURRET ? Verdict.CORRECT : Verdict.WRONG;
            default -> throw new IllegalArgumentException("未定义输出 " + cause);
        };
    }

    record Metrics(int correct, int wrong, int unknown, int unscored) {
        int known() { return correct + wrong + unknown; }

        String summary() {
            return "可评分 %d，排除 %d，准确率 %s，误判率 %s，未知率 %s".formatted(
                    known(), unscored, rate(correct), rate(wrong), rate(unknown));
        }

        private String rate(int n) {
            return known() == 0 ? "N/A" : String.format(Locale.ROOT, "%.1f%%", 100.0 * n / known());
        }
    }

    static Metrics measure(List<Prediction> predictions) {
        int correct = 0, wrong = 0, unknown = 0, unscored = 0;
        for (var p : predictions) {
            switch (score(p.sample.label, p.cause)) {
                case CORRECT -> correct++;
                case WRONG -> wrong++;
                case UNKNOWN -> unknown++;
                case UNSCORED -> unscored++;
            }
        }
        return new Metrics(correct, wrong, unknown, unscored);
    }
}
