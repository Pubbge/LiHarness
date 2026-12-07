package com.pubbge.liharness.plugins.camera.eval;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 按标准答案给回答打分，全部由代码判定：
 * <ul>
 *   <li>类型：category 相同；</li>
 *   <li>模块：两者有一方是另一方的目录前缀；</li>
 *   <li>根因 Top-1 / Top-3：cause 在回答的第一个 / 前三个里；</li>
 *   <li>证据：回答引用的证据里，至少一行能匹配 key_evidence 中的某个正则（没写 key_evidence 的题不计）。</li>
 * </ul>
 */
public final class Scorer {

    /** 一道题的得分。evidence 为 null 表示这道题不考证据。 */
    public record Score(String caseId, boolean category, boolean module, boolean causeTop1, boolean causeTop3,
            Boolean evidence, Prediction prediction, EvalCase.Answer answer) {

        boolean allCorrect() {
            return category && module && causeTop3 && (evidence == null || evidence);
        }
    }

    /** 整套题的成绩。 */
    public record Report(List<Score> scores) {

        public double rate(java.util.function.Predicate<Score> hit) {
            return scores.isEmpty() ? 0 : (double) scores.stream().filter(hit).count() / scores.size();
        }

        public double evidenceRate() {
            List<Score> judged = scores.stream().filter(s -> s.evidence() != null).toList();
            return judged.isEmpty() ? 0 : (double) judged.stream().filter(Score::evidence).count() / judged.size();
        }

        public List<Score> wrong() {
            return scores.stream().filter(s -> !s.allCorrect()).toList();
        }

        /** 打印成一张表，附上答错的题。 */
        public String render() {
            StringBuilder out = new StringBuilder();
            out.append("题目数：").append(scores.size()).append('\n');
            out.append(String.format(Locale.ROOT, "类型命中      %5.1f%%%n", rate(Score::category) * 100));
            out.append(String.format(Locale.ROOT, "模块命中      %5.1f%%%n", rate(Score::module) * 100));
            out.append(String.format(Locale.ROOT, "根因 Top-1    %5.1f%%%n", rate(Score::causeTop1) * 100));
            out.append(String.format(Locale.ROOT, "根因 Top-3    %5.1f%%%n", rate(Score::causeTop3) * 100));
            out.append(String.format(Locale.ROOT, "关键证据命中  %5.1f%%%n", evidenceRate() * 100));
            List<Score> wrong = wrong();
            if (!wrong.isEmpty()) {
                out.append("\n答错的题：\n");
                for (Score s : wrong) {
                    out.append("- ").append(s.caseId()).append("：期望 ").append(s.answer().category()).append(" / ")
                        .append(s.answer().cause()).append("，回答 ").append(s.prediction().category()).append(" / ")
                        .append(s.prediction().causes()).append('\n');
                }
            }
            return out.toString();
        }
    }

    private Scorer() {
    }

    public static Score score(EvalCase evalCase, Prediction prediction) {
        EvalCase.Answer answer = evalCase.answer();
        boolean category = same(answer.category(), prediction.category());
        boolean module = !answer.module().isEmpty() && !prediction.module().isEmpty()
            && (prediction.module().startsWith(answer.module()) || answer.module().startsWith(prediction.module()));
        List<String> top3 = prediction.causes().stream().limit(3).toList();
        boolean top1 = !top3.isEmpty() && same(answer.cause(), top3.get(0));
        boolean inTop3 = top3.stream().anyMatch(c -> same(answer.cause(), c));
        Boolean evidence = null;
        if (!answer.keyEvidence().isEmpty()) {
            List<Pattern> patterns = new ArrayList<>();
            answer.keyEvidence().forEach(p -> patterns.add(Pattern.compile(p)));
            evidence = prediction.evidence().stream().anyMatch(line -> patterns.stream().anyMatch(p -> p.matcher(line).find()));
        }
        return new Score(evalCase.id(), category, module, top1, inTop3, evidence, prediction, answer);
    }

    private static boolean same(String a, String b) {
        return a != null && b != null && !a.isBlank() && a.strip().equalsIgnoreCase(b.strip());
    }
}
