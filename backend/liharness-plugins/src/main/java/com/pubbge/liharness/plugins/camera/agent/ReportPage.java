package com.pubbge.liharness.plugins.camera.agent;

import com.pubbge.liharness.plugins.camera.CameraAnalyses;
import com.pubbge.liharness.plugins.camera.cases.CaseMatcher;
import com.pubbge.liharness.plugins.camera.detect.Finding;
import com.pubbge.liharness.plugins.camera.model.CamEvent;
import com.pubbge.liharness.plugins.camera.model.LogFile;
import com.pubbge.liharness.plugins.camera.model.LogRef;
import com.pubbge.liharness.plugins.camera.model.Tombstone;
import com.pubbge.liharness.plugins.camera.parse.CameraLogLoader;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * 把分析结果写成一个独立的 HTML 报告（样式内联，单文件，可以直接发给别人）。
 *
 * <p>原则：<b>每一个观点都带原始日志佐证</b>。结论、每个根因、每条检测器结论下面，都贴出被引用日志行前后的原文
 * （带文件名和行号，被引用的行高亮），更大范围的上下文折叠在下面，点开即可看。没有可核实证据的观点会明确标出。
 */
final class ReportPage {

    /** 证据块默认展示被引用行前后各多少行 */
    static final int CONTEXT = 8;
    /** 折叠的“更多上下文”前后各多少行 */
    static final int WIDE_CONTEXT = 60;
    /** 同一文件里相距不超过这么多行的证据合并成一块 */
    static final int MERGE_GAP = 12;
    /** 附录时间线最多的行数 */
    static final int MAX_TIMELINE = 400;

    private final CameraAnalyses.Analysis analysis;
    private final CameraReport report;
    private final String question;
    private final String source;

    ReportPage(CameraAnalyses.Analysis analysis, CameraReport report, String question, String source) {
        this.analysis = analysis;
        this.report = report;
        this.question = question == null ? "" : question.strip();
        this.source = source;
    }

    String render() {
        StringBuilder h = new StringBuilder(64 * 1024);
        String title = question.isEmpty() ? "Camera 问题分析报告" : firstLine(question);
        h.append("<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">")
            .append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
            .append("<title>").append(esc(title)).append("</title><style>").append(CSS).append("</style></head><body><main>");

        h.append("<header><div class=\"kicker\">Camera 问题分析报告</div><h1>").append(esc(title)).append("</h1>")
            .append("<div class=\"meta\">analysis_id ").append(esc(analysis.id())).append(" · ")
            .append(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))).append(" · ").append(esc(source))
            .append("</div></header>");

        if (!question.isEmpty()) {
            h.append("<section><h2>现象描述</h2><p class=\"question\">").append(esc(question)).append("</p></section>");
        }

        // ---- 结论 ----
        h.append("<section><h2>结论</h2><div class=\"verdict\"><p>").append(esc(report.summary())).append("</p>")
            .append("<div class=\"tags\"><span class=\"tag\">问题类型 ").append(esc(report.category())).append("</span>")
            .append("<span class=\"tag\">模块 ").append(esc(report.module().isEmpty() ? "未确定" : report.module())).append("</span></div></div>");
        CameraReport.RootCause top = report.rootCauses().isEmpty() ? null : report.rootCauses().get(0);
        List<LogRef> topRefs = top == null ? List.of() : resolve(top.evidence());
        if (!topRefs.isEmpty()) {
            h.append("<div class=\"sub-title\">佐证（来自 <a href=\"#cause-1\">根因 1</a>）</div>").append(evidence(topRefs));
        } else if (top != null) {
            h.append(noEvidence("结论所依据的根因没有可核实的日志证据，仅供参考。"));
        } else {
            h.append(noEvidence("这份日志里没有找到能支撑结论的错误日志，结论仅供参考。"));
        }
        h.append("</section>");

        // ---- 根因 ----
        if (!report.rootCauses().isEmpty()) {
            h.append("<section><h2>可能的根因</h2>");
            int i = 1;
            for (CameraReport.RootCause cause : report.rootCauses()) {
                h.append("<article class=\"point\" id=\"cause-").append(i).append("\"><div class=\"point-head\"><span class=\"num\">")
                    .append(i).append("</span><b>").append(esc(cause.cause())).append("</b>")
                    .append(confidence(cause.confidence()));
                if (Boolean.FALSE.equals(cause.verified())) {
                    h.append("<span class=\"tag bad\">证据未核实</span>");
                }
                h.append("</div><p>").append(esc(cause.explanation())).append("</p>");
                List<LogRef> refs = resolve(cause.evidence());
                h.append(refs.isEmpty() ? noEvidence("没有可核实的日志证据：引用的行不存在或没有给出，这个观点仅供参考。")
                    : evidence(refs));
                h.append("</article>");
                i++;
            }
            h.append("</section>");
        }

        // ---- 检测器结论 ----
        List<Finding> findings = analysis.diagnosis().findings();
        h.append("<section><h2>代码检测结论</h2><p class=\"hint\">以下由检测器从日志中确定性地得出，与模型无关。</p>");
        if (findings.isEmpty()) {
            h.append(noEvidence("没有检测器命中。"));
        }
        int j = 1;
        for (Finding f : findings) {
            h.append("<article class=\"point\"><div class=\"point-head\"><span class=\"num sub\">").append(j++).append("</span><b>")
                .append(esc(f.cause().id())).append("</b><span class=\"tag\">").append(esc(f.cause().category().id())).append("</span>")
                .append(confidence(f.confidence()));
            if (f.cause().symptom()) {
                h.append("<span class=\"tag warn\">现象</span>");
            }
            h.append("</div><p>").append(esc(f.detail())).append("</p><p class=\"hint\">").append(esc(f.cause().description()))
                .append("　模块 <code>").append(esc(f.cause().module())).append("</code></p>")
                .append(evidence(f.evidence()));
            if (!f.cause().nextSteps().isEmpty()) {
                h.append("<details class=\"steps\"><summary>怎么进一步确认</summary><ul>");
                f.cause().nextSteps().forEach(s -> h.append("<li>").append(esc(s)).append("</li>"));
                h.append("</ul></details>");
            }
            h.append("</article>");
        }
        h.append("</section>");

        // ---- crash ----
        if (!analysis.log().tombstones().isEmpty()) {
            h.append("<section><h2>Crash</h2>");
            for (Tombstone t : analysis.log().tombstones()) {
                h.append("<article class=\"point\"><div class=\"point-head\"><b>").append(esc(t.process())).append("</b><span class=\"tag bad\">")
                    .append(esc(t.signal())).append("</span></div>");
                if (!t.abortMessage().isEmpty()) {
                    h.append("<p>abort：<code>").append(esc(t.abortMessage())).append("</code></p>");
                }
                List<LogRef> refs = new ArrayList<>();
                refs.add(t.ref());
                refs.addAll(t.keyLines());
                h.append(evidence(refs)).append("</article>");
            }
            h.append("</section>");
        }

        // ---- 相似案例 ----
        if (!analysis.similar().isEmpty()) {
            h.append("<section><h2>相似历史案例</h2>");
            for (CaseMatcher.Match m : analysis.similar()) {
                h.append("<article class=\"point\"><div class=\"point-head\"><b>").append(esc(m.card().id())).append("</b>")
                    .append(esc(m.card().title().isEmpty() ? "" : " " + m.card().title()))
                    .append(String.format(Locale.ROOT, "<span class=\"tag\">相似度 %.2f</span>", m.score()))
                    .append("<span class=\"tag\">").append(esc(m.card().cause())).append("</span></div><p>当时的根因：")
                    .append(esc(m.card().rootCause())).append(m.card().fix().isEmpty() ? "" : "　修复：" + esc(m.card().fix()))
                    .append("</p><ul class=\"reasons\">");
                m.reasons().forEach(r -> h.append("<li>").append(esc(r)).append("</li>"));
                h.append("</ul><div class=\"sub-title\">当时的关键日志（案例库）</div><pre class=\"log\">");
                m.card().signature().keyLines().forEach(l -> h.append("<span class=\"ln hit\">").append(esc(l)).append("</span>"));
                h.append("</pre></article>");
            }
            h.append("</section>");
        }

        // ---- 下一步 ----
        list(h, "下一步", report.nextSteps());
        list(h, "还缺的证据", report.missingEvidence());

        // ---- 附录 ----
        h.append("<section><h2>附录</h2><details><summary>日志文件（").append(analysis.log().files().size()).append(" 个）</summary><table>")
            .append("<tr><th>文件</th><th>种类</th><th>行数</th><th>大小</th></tr>");
        for (LogFile f : analysis.log().files()) {
            h.append("<tr><td><code>").append(esc(f.name())).append("</code></td><td>").append(esc(f.kind().label())).append("</td><td>")
                .append(f.lines()).append("</td><td>").append(size(f.bytes())).append("</td></tr>");
        }
        h.append("</table></details>");
        List<CamEvent> timeline = analysis.log().events().stream().filter(e -> e.signal() != null).limit(MAX_TIMELINE).toList();
        h.append("<details><summary>camera 事件时间线（命中信号的 ").append(timeline.size()).append(" 条）</summary><pre class=\"log\">");
        for (CamEvent e : timeline) {
            h.append("<span class=\"ln\"><span class=\"no\">").append(esc(e.ref().location())).append("</span> <span class=\"sig\">")
                .append(esc(e.signal())).append("</span> ").append(esc(e.ref().text().strip())).append("</span>");
        }
        h.append("</pre></details></section>");

        h.append("<footer>由 LiHarness camera Agent 生成。证据行均由代码从原始日志读取，行号对应上传时的文件。</footer>")
            .append("</main></body></html>");
        return h.toString();
    }

    /** “文件:行号” → 日志行；不存在的丢弃。 */
    private List<LogRef> resolve(List<String> refs) {
        List<LogRef> out = new ArrayList<>();
        for (String ref : refs) {
            EvidenceCheck.resolve(ref, analysis.log()).ifPresent(r -> out.add(new LogRef(r.file().name(), r.line(), "")));
        }
        return out;
    }

    /** 证据块：同一文件里相近的行合并，展示前后 CONTEXT 行，更大范围折叠。 */
    private String evidence(List<LogRef> refs) {
        Map<String, TreeSet<Integer>> byFile = new LinkedHashMap<>();
        for (LogRef ref : refs) {
            byFile.computeIfAbsent(ref.file(), k -> new TreeSet<>()).add(ref.line());
        }
        StringBuilder h = new StringBuilder("<div class=\"evidence\">");
        for (Map.Entry<String, TreeSet<Integer>> entry : byFile.entrySet()) {
            Optional<LogFile> file = analysis.log().file(entry.getKey());
            if (file.isEmpty()) {
                continue;
            }
            for (List<Integer> group : groups(entry.getValue())) {
                h.append(block(file.get(), group));
            }
        }
        return h.append("</div>").toString();
    }

    private String block(LogFile file, List<Integer> hits) {
        Set<Integer> hit = Set.copyOf(hits);
        int first = hits.get(0);
        int last = hits.get(hits.size() - 1);
        int from = Math.max(1, first - CONTEXT);
        int to = Math.min(file.lines(), last + CONTEXT);
        StringBuilder h = new StringBuilder("<figure><figcaption><code>").append(esc(file.name())).append("</code> 第 ")
            .append(hits.size() == 1 ? String.valueOf(first) : first + "–" + last).append(" 行</figcaption>");
        h.append("<pre class=\"log\">").append(lines(file, from, to, hit)).append("</pre>");
        int wideFrom = Math.max(1, first - WIDE_CONTEXT);
        int wideTo = Math.min(file.lines(), last + WIDE_CONTEXT);
        if (wideFrom < from || wideTo > to) {
            h.append("<details><summary>展开更多上下文（第 ").append(wideFrom).append("–").append(wideTo).append(" 行）</summary><pre class=\"log\">")
                .append(lines(file, wideFrom, wideTo, hit)).append("</pre></details>");
        }
        return h.append("</figure>").toString();
    }

    private static String lines(LogFile file, int from, int to, Set<Integer> hit) {
        StringBuilder h = new StringBuilder();
        List<String> lines = CameraLogLoader.readLines(file.path(), from, to - from + 1);
        for (int i = 0; i < lines.size(); i++) {
            int no = from + i;
            h.append("<span class=\"ln").append(hit.contains(no) ? " hit" : "").append("\"><span class=\"no\">").append(no)
                .append("</span>").append(esc(lines.get(i))).append("</span>");
        }
        return h.toString();
    }

    private static List<List<Integer>> groups(TreeSet<Integer> lines) {
        List<List<Integer>> groups = new ArrayList<>();
        List<Integer> current = new ArrayList<>();
        for (int line : lines) {
            if (!current.isEmpty() && line - current.get(current.size() - 1) > MERGE_GAP) {
                groups.add(current);
                current = new ArrayList<>();
            }
            current.add(line);
        }
        if (!current.isEmpty()) {
            groups.add(current);
        }
        return groups;
    }

    private static void list(StringBuilder h, String title, List<String> items) {
        if (items.isEmpty()) {
            return;
        }
        h.append("<section><h2>").append(esc(title)).append("</h2><ul>");
        items.forEach(i -> h.append("<li>").append(esc(i)).append("</li>"));
        h.append("</ul></section>");
    }

    private static String noEvidence(String text) {
        return "<p class=\"no-evidence\">⚠ " + esc(text) + "</p>";
    }

    private static String confidence(double value) {
        String level = value >= 0.7 ? "high" : value >= 0.4 ? "mid" : "low";
        return String.format(Locale.ROOT, "<span class=\"conf %s\">置信度 %.2f</span>", level, value);
    }

    private static String size(long bytes) {
        return bytes < 1024 * 1024 ? (bytes / 1024) + " KB" : String.format(Locale.ROOT, "%.1f MB", bytes / 1024.0 / 1024.0);
    }

    private static String firstLine(String text) {
        String line = text.lines().findFirst().orElse("").strip();
        return line.length() > 60 ? line.substring(0, 60) + "…" : line;
    }

    static String esc(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(text.length() + 16);
        for (char c : text.toCharArray()) {
            switch (c) {
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '&' -> out.append("&amp;");
                case '"' -> out.append("&quot;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }

    private static final String CSS = """
        :root{--bg:#f6f7f9;--panel:#fff;--text:#1f2328;--muted:#656d76;--border:#d8dee4;--accent:#3b5bdb;--hit:#fff4c2;
          --bad:#c92a2a;--bad-soft:#fff0f0;--warn:#b35c00;--good:#2b8a3e;--code:#f6f8fa}
        @media (prefers-color-scheme:dark){:root{--bg:#16181d;--panel:#1e2128;--text:#e6e8eb;--muted:#9aa1ab;--border:#30353d;
          --accent:#7b93ff;--hit:#4a3f12;--bad:#ff8787;--bad-soft:#3a1f22;--warn:#ffb057;--good:#69db7c;--code:#14161a}}
        *{box-sizing:border-box}body{margin:0;background:var(--bg);color:var(--text);
          font:15px/1.65 -apple-system,BlinkMacSystemFont,"PingFang SC","Microsoft YaHei","Segoe UI",sans-serif}
        main{max-width:1080px;margin:0 auto;padding:40px 28px 60px}
        header{margin-bottom:28px}.kicker{color:var(--accent);font-weight:600;font-size:13px;letter-spacing:.04em}
        h1{margin:6px 0 8px;font-size:28px;line-height:1.3}.meta{color:var(--muted);font-size:13px}
        section{background:var(--panel);border:1px solid var(--border);border-radius:14px;padding:22px 26px;margin:18px 0}
        h2{margin:0 0 14px;font-size:19px}.question{white-space:pre-wrap;margin:0}
        .verdict p{font-size:17px;font-weight:500;margin:0 0 10px}.tags{display:flex;gap:8px;flex-wrap:wrap}
        .tag{display:inline-block;padding:1px 9px;border:1px solid var(--border);border-radius:999px;font-size:12px;color:var(--muted)}
        .tag.bad{color:var(--bad);border-color:var(--bad)}.tag.warn{color:var(--warn);border-color:var(--warn)}
        .hint{color:var(--muted);font-size:13px}a{color:var(--accent)}
        .point{border-top:1px solid var(--border);padding:18px 0 4px}.point:first-of-type{border-top:0;padding-top:4px}
        .point-head{display:flex;align-items:center;gap:10px;flex-wrap:wrap}.point-head b{font-size:16px}
        .num{display:inline-grid;place-items:center;width:24px;height:24px;border-radius:50%;background:var(--accent);color:#fff;font-size:13px;font-weight:600}
        .num.sub{background:var(--muted)}
        .conf{font-size:12px;font-weight:600;padding:1px 8px;border-radius:6px}.conf.high{color:var(--good)}.conf.mid{color:var(--warn)}.conf.low{color:var(--bad)}
        .no-evidence{background:var(--bad-soft);color:var(--bad);padding:10px 14px;border-radius:10px;font-size:14px}
        figure{margin:12px 0}figcaption{font-size:12.5px;color:var(--muted);margin-bottom:4px}
        pre.log{margin:0;background:var(--code);border:1px solid var(--border);border-radius:10px;padding:10px 0;overflow-x:auto;
          font:12.5px/1.55 ui-monospace,SFMono-Regular,Menlo,Consolas,monospace}
        .ln{display:block;padding:0 14px;white-space:pre}.ln.hit{background:var(--hit);font-weight:600}
        .no{display:inline-block;min-width:52px;color:var(--muted);user-select:none;text-align:right;margin-right:14px}
        .sig{color:var(--accent)}details{margin:8px 0}summary{cursor:pointer;color:var(--accent);font-size:13px}
        .sub-title{font-size:12.5px;color:var(--muted);margin:8px 0 4px}.reasons{margin:6px 0;color:var(--muted);font-size:13.5px}
        table{border-collapse:collapse;width:100%;font-size:13px;margin-top:8px}td,th{border-bottom:1px solid var(--border);padding:6px 8px;text-align:left}
        code{font-family:ui-monospace,SFMono-Regular,Menlo,Consolas,monospace;font-size:.92em}
        footer{color:var(--muted);font-size:12px;text-align:center;margin-top:28px}
        @media print{body{background:#fff}section{break-inside:avoid-page}details{display:block}}
        """;
}
