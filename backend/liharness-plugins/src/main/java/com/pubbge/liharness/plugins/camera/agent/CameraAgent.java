package com.pubbge.liharness.plugins.camera.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.pubbge.liharness.agent.Agent;
import com.pubbge.liharness.agent.AgentException;
import com.pubbge.liharness.agent.AgentRun;
import com.pubbge.liharness.llm.Attachment;
import com.pubbge.liharness.plugins.camera.AnalysisText;
import com.pubbge.liharness.plugins.camera.CameraAnalyses;
import com.pubbge.liharness.plugins.camera.cases.CaseMatcher;
import com.pubbge.liharness.plugins.camera.detect.Finding;
import com.pubbge.liharness.plugins.camera.model.Cause;
import com.pubbge.liharness.plugins.camera.model.LogRef;
import com.pubbge.liharness.plugins.camera.parse.CameraLogLoader;
import com.pubbge.liharness.session.SessionEntry;
import com.pubbge.liharness.session.SessionEvent;
import com.pubbge.liharness.session.TurnOutcome;
import java.io.IOException;
import java.lang.System.Logger.Level;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Camera 问题分析的主流程，用代码固定下来：
 * <ol>
 *   <li>收集日志：本条消息的附件，以及消息里写的路径；</li>
 *   <li>解析成领域模型、运行全部检测器（{@link CameraAnalyses}）；</li>
 *   <li>把代码的分析结果交给分析员（模型）推理，要求按固定结构输出报告；</li>
 *   <li>用代码核对报告里引用的每一条证据，第一根因没有有效证据时打回重做一次；</li>
 *   <li>写出最终报告：对话里一份摘要，另存一份 HTML 报告（每个观点都附原始日志），并把结构化结果存成 report.json。</li>
 * </ol>
 * 模型不可用或分析员失败时，直接输出检测器的结论。
 */
public final class CameraAgent implements Agent {

    public static final String NAME = "camera";
    private static final System.Logger LOG = System.getLogger(CameraAgent.class.getName());
    private static final ObjectMapper MAPPER = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    /** 消息里写的绝对路径或 ~ 开头的路径 */
    private static final Pattern PATH = Pattern.compile("(?:^|\\s)((?:~|/)[^\\s\"'`，。；]+)");
    /** 分析员最多重做的次数（证据核对不过时） */
    static final int MAX_RETRIES = 1;

    private final CameraAnalyses analyses;
    private final Path reportsDirectory;

    /**
     * @param reportsDirectory HTML 报告的存放目录
     */
    public CameraAgent(CameraAnalyses analyses, Path reportsDirectory) {
        this.analyses = analyses;
        this.reportsDirectory = reportsDirectory;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return "Camera 问题分析：上传日志（logcat、dmesg、tombstone、bugreport.zip）并描述现象，按 camera 领域模型定位根因";
    }

    @Override
    public Set<String> dependsOn() {
        return Set.of(CameraAnalyst.NAME);
    }

    @Override
    public void run(AgentRun run) {
        List<Path> logs = collectLogs(run);
        if (logs.isEmpty()) {
            run.reply("没有找到日志。请上传 logcat、dmesg、tombstone 或 bugreport.zip（可以多个），"
                + "或者在消息里写上日志所在的路径，再描述一下现象。");
            return;
        }
        CameraAnalyses.Analysis analysis;
        try {
            analysis = analyses.analyze(logs);
        } catch (IOException e) {
            run.endWith(TurnOutcome.FAILED, "读取日志失败：" + e.getMessage());
            return;
        }
        run.cancel().throwIfCancelled();

        CameraReport report;
        String source;
        try {
            report = consultAnalyst(run, analysis);
            source = "分析员推理，证据已由代码逐条核对";
        } catch (AgentException | IllegalArgumentException e) {
            LOG.log(Level.INFO, "分析员没有给出可用的报告，改用检测器结论：" + e.getMessage());
            report = fromDiagnosis(analysis);
            source = "检测器结论（分析员不可用：" + e.getMessage() + "）";
        }
        save(analysis, report);
        saveQuestion(analysis, run.input());
        Path html = writeHtml(analysis, report, run.input(), source);
        run.reply(render(analysis, report, source, html));
    }

    private CameraReport consultAnalyst(AgentRun run, CameraAnalyses.Analysis analysis) {
        String brief = brief(run.input(), analysis);
        CameraReport report = run.delegate(CameraAnalyst.NAME, brief, CameraReport.class);
        EvidenceCheck.Result checked = EvidenceCheck.check(report, analysis.log());
        for (int retry = 0; retry < MAX_RETRIES && checked.topUnverified(); retry++) {
            String feedback = brief + "\n\n## 上一次的报告没有通过证据核对\n第一个根因没有任何有效证据。以下引用不存在："
                + String.join("、", checked.invalid())
                + "\n证据必须是工具结果里出现过的“文件:行号”。请先用 camera_search 或 camera_context 找到原文再引用。";
            checked = EvidenceCheck.check(run.delegate(CameraAnalyst.NAME, feedback, CameraReport.class), analysis.log());
        }
        return checked.report();
    }

    /** 交给分析员的任务：现象描述 + 代码已经得出的结论 + 输出格式。 */
    static String brief(String question, CameraAnalyses.Analysis analysis) {
        String causes = Arrays.stream(Cause.values())
            .map(c -> "- " + c.id() + "（" + c.category().id() + "，" + c.module() + "）：" + c.description())
            .collect(Collectors.joining("\n"));
        return "## 现象描述\n" + (question.isBlank() ? "（用户没有描述，只给了日志）" : question.strip())
            + "\n\n## 代码分析结果\n" + AnalysisText.header(analysis) + "\n诊断结论（按可能性排序）：\n"
            + AnalysisText.findings(analysis)
            + "\n\n## 根因分类（cause 字段必须从这里选，都不合适写 other）\n" + causes
            + "\n\n## 输出格式\n只输出一个 JSON 对象：\n"
            + "{\"category\": \"问题类型\", \"module\": \"根因所在模块\", \"summary\": \"一两句话的结论\",\n"
            + " \"rootCauses\": [{\"cause\": \"根因分类\", \"explanation\": \"针对这份日志的解释\", \"confidence\": 0.0到1.0,"
            + " \"evidence\": [\"文件:行号\"]}],\n"
            + " \"nextSteps\": [\"确认或修改步骤\"], \"missingEvidence\": [\"还需要补抓什么\"]}\n"
            + "rootCauses 按可能性排序，最多三个；evidence 只能写工具结果里出现过的 文件:行号。";
    }

    /** 不经过模型：直接把检测器的前三条结论写成报告。 */
    static CameraReport fromDiagnosis(CameraAnalyses.Analysis analysis) {
        List<Finding> top = analysis.diagnosis().top(3);
        List<CameraReport.RootCause> causes = new ArrayList<>();
        for (Finding f : top) {
            causes.add(new CameraReport.RootCause(f.cause().id(), f.detail(), f.confidence(),
                f.evidence().stream().map(LogRef::location).toList(), true));
        }
        Cause first = top.isEmpty() ? Cause.UNKNOWN : top.get(0).cause();
        String summary = top.isEmpty() ? Cause.UNKNOWN.description() : first.description() + "。" + top.get(0).detail();
        return new CameraReport(first.category().id(), first.module(), summary, causes, first.nextSteps(),
            top.isEmpty() ? Cause.UNKNOWN.nextSteps() : List.of());
    }

    static String render(CameraAnalyses.Analysis analysis, CameraReport report, String source, Path html) {
        StringBuilder out = new StringBuilder();
        if (html != null) {
            out.append("📄 [打开完整 HTML 报告](").append(html.toAbsolutePath()).append(")：每个结论下面都附有原始日志\n\n");
        }
        out.append("## 结论\n\n").append(report.summary()).append("\n\n")
            .append("**问题类型**：").append(report.category())
            .append("　**模块**：`").append(report.module().isEmpty() ? "未确定" : report.module()).append("`\n\n");
        if (!report.rootCauses().isEmpty()) {
            out.append("### 可能的根因\n\n");
            int index = 1;
            for (CameraReport.RootCause cause : report.rootCauses()) {
                out.append(index++).append(". **").append(cause.cause()).append("**")
                    .append(String.format(Locale.ROOT, "（置信度 %.2f）", cause.confidence()))
                    .append(Boolean.FALSE.equals(cause.verified()) ? " ⚠ 证据未核实" : "")
                    .append("：").append(cause.explanation()).append('\n');
                for (String ref : cause.evidence()) {
                    out.append("   - `").append(ref).append("`  ").append(lineText(analysis, ref)).append('\n');
                }
            }
            out.append('\n');
        }
        list(out, "### 下一步", report.nextSteps());
        list(out, "### 还缺的证据", report.missingEvidence());
        if (!analysis.similar().isEmpty()) {
            out.append("### 相似历史案例\n\n");
            for (CaseMatcher.Match m : analysis.similar()) {
                out.append(String.format(Locale.ROOT, "- **%s**（相似度 %.2f）%s：根因 `%s`，%s", m.card().id(), m.score(),
                    m.card().title().isEmpty() ? "" : " " + m.card().title(), m.card().cause(), m.card().rootCause()));
                if (!m.card().fix().isEmpty()) {
                    out.append("，修复 ").append(m.card().fix());
                }
                out.append("\n  - ").append(String.join("；", m.reasons())).append('\n');
            }
            out.append('\n');
        }
        out.append("<sub>analysis_id ").append(analysis.id()).append(" · ").append(source).append(" · 检测器结论 ")
            .append(analysis.diagnosis().findings().size()).append(" 条 · 查清根因后可在 设置 → Camera 案例库 用这个 analysis_id 存为案例</sub>");
        return out.toString();
    }

    private static void list(StringBuilder out, String title, List<String> items) {
        if (items.isEmpty()) {
            return;
        }
        out.append(title).append("\n\n");
        items.forEach(item -> out.append("- ").append(item).append('\n'));
        out.append('\n');
    }

    private static String lineText(CameraAnalyses.Analysis analysis, String ref) {
        return EvidenceCheck.resolve(ref, analysis.log())
            .map(r -> CameraLogLoader.readLines(r.file().path(), r.line(), 1))
            .filter(lines -> !lines.isEmpty())
            .map(lines -> {
                String text = lines.get(0).strip();
                return "`" + (text.length() > 200 ? text.substring(0, 200) + "…" : text).replace("`", "'") + "`";
            })
            .orElse("");
    }

    private static void save(CameraAnalyses.Analysis analysis, CameraReport report) {
        try {
            Files.writeString(analysis.directory().resolve("report.json"), MAPPER.writeValueAsString(report));
        } catch (IOException e) {
            LOG.log(Level.DEBUG, "保存报告失败：" + e.getMessage());
        }
    }

    /**
     * 写 HTML 报告。报告放在插件数据目录的 reports/ 下，不随分析缓存清理，可以长期保留、直接发给别人。
     *
     * @return 报告路径；写入失败时返回 null（不影响对话里的文字报告）
     */
    private Path writeHtml(CameraAnalyses.Analysis analysis, CameraReport report, String question, String source) {
        try {
            Path dir = Files.createDirectories(reportsDirectory);
            String name = LocalDate.now() + "-" + analysis.id() + ".html";
            Path file = dir.resolve(name);
            Files.writeString(file, new ReportPage(analysis, report, question, source).render());
            return file;
        } catch (IOException | RuntimeException e) {
            LOG.log(Level.WARNING, "写 HTML 报告失败：" + e.getMessage());
            return null;
        }
    }

    /** 存下现象描述，保存为案例时预填。 */
    private static void saveQuestion(CameraAnalyses.Analysis analysis, String question) {
        try {
            Files.writeString(analysis.directory().resolve("question.md"), question == null ? "" : question.strip());
        } catch (IOException e) {
            LOG.log(Level.DEBUG, "保存现象描述失败：" + e.getMessage());
        }
    }

    /** 本条消息的附件（图片除外），加上消息文字里出现的、真实存在的路径。 */
    private static List<Path> collectLogs(AgentRun run) {
        List<Path> paths = new ArrayList<>();
        List<SessionEntry> entries = run.session().entries();
        for (int i = entries.size() - 1; i >= 0; i--) {
            if (entries.get(i).event() instanceof SessionEvent.UserMessage user) {
                for (Attachment attachment : user.attachments()) {
                    if (!attachment.viewableImage()) {
                        paths.add(Path.of(attachment.path()));
                    }
                }
                break;
            }
        }
        Matcher m = PATH.matcher(run.input());
        while (m.find()) {
            String text = m.group(1);
            Path path = Path.of(text.startsWith("~") ? System.getProperty("user.home") + text.substring(1) : text);
            if (Files.exists(path) && path.toAbsolutePath().normalize().startsWith(run.workspace().toAbsolutePath().normalize())) {
                paths.add(path);
            }
        }
        return paths.stream().filter(Files::exists).distinct().toList();
    }
}
