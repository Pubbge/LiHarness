package com.pubbge.liharness.plugins.camera.eval;

import com.pubbge.liharness.plugins.camera.cases.CaseCard;
import com.pubbge.liharness.plugins.camera.cases.CaseMatcher;
import com.pubbge.liharness.plugins.camera.cases.CaseSignature;
import com.pubbge.liharness.plugins.camera.detect.Detector;
import com.pubbge.liharness.plugins.camera.detect.Diagnoser;
import com.pubbge.liharness.plugins.camera.model.CameraLog;
import com.pubbge.liharness.plugins.camera.parse.CameraLogLoader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 案例匹配的留一法评测：把每道题当成新 bug，其余的题当案例库，看能不能把同一根因的历史案例排进前三。
 * 只有在其余题目里存在同一根因的题才计分——案例库里没有同类，匹配不到是对的。
 */
public final class CaseRecallEval {

    /** 一道题的结果。matched 是排进前三的案例 id。 */
    public record Item(String caseId, String cause, boolean hasPeer, boolean hit, List<String> matched) {
    }

    public record Report(List<Item> items) {

        /** 有同类案例的题里，前三命中同类的比例。 */
        public double recall() {
            List<Item> judged = items.stream().filter(Item::hasPeer).toList();
            return judged.isEmpty() ? 0 : (double) judged.stream().filter(Item::hit).count() / judged.size();
        }

        /** 没有同类案例的题里，错误地匹配到了别的案例的比例（越低越好）。 */
        public double falseMatchRate() {
            List<Item> lonely = items.stream().filter(i -> !i.hasPeer()).toList();
            return lonely.isEmpty() ? 0 : (double) lonely.stream().filter(i -> !i.matched().isEmpty()).count() / lonely.size();
        }

        public String render() {
            long judged = items.stream().filter(Item::hasPeer).count();
            StringBuilder out = new StringBuilder("案例匹配（留一法）\n");
            out.append(String.format(Locale.ROOT, "有同类案例的题 %d 道，Top-3 命中同类 %5.1f%%%n", judged, recall() * 100));
            out.append(String.format(Locale.ROOT, "没有同类案例的题 %d 道，误匹配 %5.1f%%%n", items.size() - judged, falseMatchRate() * 100));
            items.stream().filter(i -> i.hasPeer() && !i.hit())
                .forEach(i -> out.append("- 没找到同类：").append(i.caseId()).append("（").append(i.cause()).append("），匹配到 ")
                    .append(i.matched()).append('\n'));
            return out.toString();
        }
    }

    private CaseRecallEval() {
    }

    public static Report run(Path casesDir, List<? extends Detector> detectors) throws IOException {
        List<EvalCase> cases = EvalCase.loadAll(casesDir);
        List<CaseCard> cards = new ArrayList<>();
        for (EvalCase c : cases) {
            cards.add(new CaseCard(c.id(), "", c.answer().category(), c.answer().cause(), c.answer().module(),
                c.answer().rootCause(), "", "", "", c.answer().keyEvidence(), signature(c, detectors)));
        }
        List<Item> items = new ArrayList<>();
        for (int i = 0; i < cards.size(); i++) {
            CaseCard query = cards.get(i);
            List<CaseCard> others = new ArrayList<>(cards);
            others.remove(i);
            boolean hasPeer = others.stream().anyMatch(o -> o.cause().equalsIgnoreCase(query.cause()));
            List<CaseMatcher.Match> matches = CaseMatcher.match(query.signature(), others);
            boolean hit = matches.stream().anyMatch(m -> m.card().cause().equalsIgnoreCase(query.cause()));
            items.add(new Item(query.id(), query.cause(), hasPeer, hit, matches.stream().map(m -> m.card().id()).toList()));
        }
        return new Report(items);
    }

    private static CaseSignature signature(EvalCase c, List<? extends Detector> detectors) throws IOException {
        CameraLog log = CameraLogLoader.load(List.of(c.logs()), Files.createTempDirectory("case-eval-"));
        return CaseSignature.of(log, Diagnoser.diagnose(log, detectors));
    }
}
