package com.pubbge.liharness.plugins.camera.cases;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 把一个 bug 的特征和案例库里的案例逐个打分，四项加权：
 * <table>
 *   <tr><td>信号重合</td><td>{@value #W_SIGNALS}</td><td>加权 Jaccard，根因类信号权重 1，现象类 {@value #SYMPTOM_WEIGHT}</td></tr>
 *   <tr><td>首要错误</td><td>{@value #W_PRIMARY}</td><td>诊断第一的根因分类是否相同</td></tr>
 *   <tr><td>关键字段</td><td>{@value #W_ATTRS}</td><td>两边都有的字段里，取值一致的比例</td></tr>
 *   <tr><td>关键日志</td><td>{@value #W_LINES}</td><td>归一化后的日志行，逐行取最相似的一行，求平均</td></tr>
 * </table>
 * 某一项两边都没有数据时（例如都没有关键字段），这一项不参与，其余权重按比例放大。
 * 低于 {@value #THRESHOLD} 的不算相似，最多返回 {@value #MAX_RESULTS} 个。
 */
public final class CaseMatcher {

    static final double W_SIGNALS = 0.4;
    static final double W_PRIMARY = 0.25;
    static final double W_ATTRS = 0.2;
    static final double W_LINES = 0.15;
    static final double SYMPTOM_WEIGHT = 0.3;
    public static final double THRESHOLD = 0.5;
    public static final int MAX_RESULTS = 3;

    /**
     * 一个相似案例。
     *
     * @param reasons 重合了什么，给人看的
     */
    public record Match(CaseCard card, double score, List<String> reasons) {
    }

    private CaseMatcher() {
    }

    public static List<Match> match(CaseSignature query, List<CaseCard> cards) {
        List<Match> matches = new ArrayList<>();
        for (CaseCard card : cards) {
            Match m = score(query, card);
            if (m.score() >= THRESHOLD) {
                matches.add(m);
            }
        }
        matches.sort(Comparator.comparingDouble(Match::score).reversed());
        return matches.stream().limit(MAX_RESULTS).toList();
    }

    static Match score(CaseSignature a, CaseCard card) {
        CaseSignature b = card.signature();
        List<String> reasons = new ArrayList<>();
        double total = 0;
        double weights = 0;

        if (!a.signals().isEmpty() || !b.signals().isEmpty()) {
            double s = weightedJaccard(a.signals(), b.signals());
            total += W_SIGNALS * s;
            weights += W_SIGNALS;
            Set<String> common = new HashSet<>(a.signals());
            common.retainAll(b.signals());
            if (!common.isEmpty()) {
                reasons.add("信号重合 " + common.size() + "/" + union(a.signals(), b.signals()) + "：" + String.join("、", common.stream().sorted().toList()));
            }
        }
        if (!a.primary().isEmpty() || !b.primary().isEmpty()) {
            boolean same = a.primary().equals(b.primary());
            total += same ? W_PRIMARY : 0;
            weights += W_PRIMARY;
            if (same) {
                reasons.add("首要错误相同：" + a.primary());
            }
        }
        Set<String> keys = new HashSet<>(a.attrs().keySet());
        keys.retainAll(b.attrs().keySet());
        if (!keys.isEmpty()) {
            List<String> equal = keys.stream().filter(k -> same(a.attrs().get(k), b.attrs().get(k))).sorted().toList();
            total += W_ATTRS * equal.size() / keys.size();
            weights += W_ATTRS;
            if (!equal.isEmpty()) {
                reasons.add("关键字段一致：" + String.join("、", equal.stream().map(k -> k + "=" + a.attrs().get(k)).toList()));
            }
            List<String> differ = keys.stream().filter(k -> !same(a.attrs().get(k), b.attrs().get(k))).sorted().toList();
            if (!differ.isEmpty()) {
                // 例如同是 crash 但栈顶函数不同，很可能是另一个问题，要让人看到
                reasons.add("关键字段不同：" + String.join("、", differ.stream()
                    .map(k -> k + " " + a.attrs().get(k) + " ≠ " + b.attrs().get(k)).toList()));
            }
        }
        if (!a.keyLines().isEmpty() && !b.keyLines().isEmpty()) {
            double s = lineSimilarity(a.keyLines(), b.keyLines());
            total += W_LINES * s;
            weights += W_LINES;
            if (s >= 0.6) {
                reasons.add(String.format(Locale.ROOT, "关键日志相似度 %.2f", s));
            }
        }
        double score = weights == 0 ? 0 : total / weights;
        return new Match(card, score, reasons);
    }

    private static double weightedJaccard(Set<String> a, Set<String> b) {
        double inter = 0;
        double uni = 0;
        Set<String> all = new HashSet<>(a);
        all.addAll(b);
        for (String s : all) {
            double w = CaseSignature.SYMPTOM_SIGNALS.contains(s) ? SYMPTOM_WEIGHT : 1.0;
            uni += w;
            if (a.contains(s) && b.contains(s)) {
                inter += w;
            }
        }
        return uni == 0 ? 0 : inter / uni;
    }

    private static int union(Set<String> a, Set<String> b) {
        Set<String> all = new HashSet<>(a);
        all.addAll(b);
        return all.size();
    }

    /** 对 a 的每一行，在 b 里找最相似的一行（词的 Jaccard），取平均。 */
    static double lineSimilarity(List<String> a, List<String> b) {
        List<Set<String>> left = a.stream().map(CaseMatcher::tokens).toList();
        List<Set<String>> right = b.stream().map(CaseMatcher::tokens).toList();
        double sum = 0;
        for (Set<String> x : left) {
            double best = 0;
            for (Set<String> y : right) {
                best = Math.max(best, jaccard(x, y));
            }
            sum += best;
        }
        return sum / left.size();
    }

    private static Set<String> tokens(String line) {
        Set<String> tokens = new HashSet<>();
        for (String t : CaseSignature.normalize(line).split("[^\\p{L}\\p{N}_#]+")) {
            if (t.length() > 1) {
                tokens.add(t);
            }
        }
        return tokens;
    }

    private static double jaccard(Set<String> x, Set<String> y) {
        if (x.isEmpty() && y.isEmpty()) {
            return 0;
        }
        Set<String> inter = new HashSet<>(x);
        inter.retainAll(y);
        Set<String> uni = new HashSet<>(x);
        uni.addAll(y);
        return (double) inter.size() / uni.size();
    }

    private static boolean same(String x, String y) {
        return x != null && y != null && x.strip().equalsIgnoreCase(y.strip());
    }

    /** 方便测试：把特征当作一张没有其他信息的卡。 */
    static CaseCard cardOf(String id, String cause, CaseSignature signature) {
        return new CaseCard(id, id, "", cause, "", "", "", "", "", List.of(), signature);
    }
}
