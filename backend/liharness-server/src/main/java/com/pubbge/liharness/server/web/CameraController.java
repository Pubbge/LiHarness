package com.pubbge.liharness.server.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pubbge.liharness.plugins.camera.CameraAnalyses;
import com.pubbge.liharness.plugins.camera.cases.CaseCard;
import com.pubbge.liharness.plugins.camera.cases.CaseLibrary;
import com.pubbge.liharness.plugins.camera.detect.Finding;
import com.pubbge.liharness.plugins.camera.model.Category;
import com.pubbge.liharness.plugins.camera.model.Cause;
import com.pubbge.liharness.plugins.camera.model.LogFile;
import com.pubbge.liharness.runtime.Harness;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Camera 案例库：列出案例、从一次分析保存案例、删除案例。只有人确认过根因才会入库，模型不能直接写。
 */
@RestController
@RequestMapping("/api/camera")
class CameraController {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final Harness harness;

    CameraController(Harness harness) {
        this.harness = harness;
    }

    @GetMapping("/cases")
    CaseList cases() {
        CaseLibrary library = analyses().cases();
        return new CaseList(library.root().toString(), library.all().stream().map(CaseView::of).toList(), causes());
    }

    /** 一次分析的概要，用于“保存为案例”表单的预填：优先用 camera Agent 的报告，没有时用检测器的第一条结论。 */
    @GetMapping("/analyses/{id}")
    AnalysisView analysis(@PathVariable String id) {
        CameraAnalyses.Analysis analysis = find(id);
        String category = analysis.diagnosis().category().id();
        String cause = "";
        String module = "";
        String rootCause = "";
        List<Finding> top = analysis.diagnosis().top(1);
        if (!top.isEmpty()) {
            cause = top.get(0).cause().id();
            module = top.get(0).cause().module();
            rootCause = top.get(0).detail();
        }
        Path report = analysis.directory().resolve("report.json");
        if (Files.isRegularFile(report)) {
            try {
                JsonNode node = MAPPER.readTree(report.toFile());
                category = node.path("category").asText(category);
                module = node.path("module").asText(module);
                rootCause = node.path("summary").asText(rootCause);
                JsonNode first = node.path("rootCauses").path(0);
                if (first.has("cause")) {
                    cause = first.path("cause").asText(cause);
                }
            } catch (IOException e) {
                // 报告坏了就用检测器结论
            }
        }
        return new AnalysisView(analysis.id(), analysis.log().files().stream().map(LogFile::name).toList(), read(analysis, "question.md"),
            category, cause, module, rootCause, analysis.signature().signals().stream().sorted().toList(),
            analysis.signature().primary());
    }

    /** 从一次分析保存案例。特征由代码从这次分析生成；根因、修复等由人填写。 */
    @PostMapping("/cases")
    CaseView save(@RequestBody SaveCase request) throws IOException {
        CameraAnalyses.Analysis analysis = find(request.analysisId());
        if (request.id() == null || !request.id().strip().matches("[A-Za-z0-9._-]{1,80}")) {
            throw new BadRequestException("请填写案例编号（例如 CR 号），只能包含字母、数字、点、短横线和下划线");
        }
        if (request.rootCause() == null || request.rootCause().isBlank()) {
            throw new BadRequestException("请填写确认后的根因");
        }
        String cause = check(request.cause(), "根因分类", Arrays.stream(Cause.values()).map(Cause::id).toList());
        String category = check(request.category(), "问题类型", Arrays.stream(Category.values()).map(Category::id).toList());
        CaseCard card = new CaseCard(request.id().strip(), request.title(), category, cause, request.module(),
            request.rootCause(), request.fix(), request.confirmedBy(), LocalDate.now().toString(),
            request.keyEvidence() == null ? List.of() : request.keyEvidence().stream().filter(s -> !s.isBlank()).toList(),
            analysis.signature());
        try {
            analyses().cases().save(card, request.question(),
                request.includeLogs() ? CameraAnalyses.excerpt(analysis) : null);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException(e.getMessage());
        }
        return CaseView.of(card);
    }

    @DeleteMapping("/cases/{id}")
    ResponseEntity<Void> delete(@PathVariable String id) throws IOException {
        return analyses().cases().delete(id) ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
    }

    private CameraAnalyses analyses() {
        return harness.service(CameraAnalyses.class)
            .orElseThrow(() -> new IllegalStateException("Camera 功能不可用，请在“插件”里启用 camera 插件"));
    }

    private CameraAnalyses.Analysis find(String id) {
        return analyses().find(id).orElseThrow(() -> new BadRequestException(
            "找不到 analysis_id 为 " + id + " 的分析：只保留最近几次，应用重启后也会清空。请重新让 camera Agent 分析一次"));
    }

    private static String read(CameraAnalyses.Analysis analysis, String name) {
        try {
            Path file = analysis.directory().resolve(name);
            return Files.isRegularFile(file) ? Files.readString(file, StandardCharsets.UTF_8) : "";
        } catch (IOException e) {
            return "";
        }
    }

    private static String check(String value, String what, List<String> allowed) {
        String v = value == null ? "" : value.strip().toLowerCase(Locale.ROOT);
        if (v.equals("other") || allowed.contains(v)) {
            return v;
        }
        throw new BadRequestException(what + "不认识：" + value);
    }

    private static List<CauseView> causes() {
        return Arrays.stream(Cause.values())
            .map(c -> new CauseView(c.id(), c.category().id(), c.module(), c.description())).toList();
    }

    record CaseList(String directory, List<CaseView> cases, List<CauseView> causes) {
    }

    record CauseView(String id, String category, String module, String description) {
    }

    record CaseView(String id, String title, String category, String cause, String module, String rootCause, String fix,
            String confirmedBy, String created, List<String> signals) {

        static CaseView of(CaseCard c) {
            return new CaseView(c.id(), c.title(), c.category(), c.cause(), c.module(), c.rootCause(), c.fix(),
                c.confirmedBy(), c.created(), c.signature().signals().stream().sorted().toList());
        }
    }

    record AnalysisView(String id, List<String> files, String question, String category, String cause, String module,
            String rootCause, List<String> signals, String primary) {
    }

    /**
     * @param includeLogs 是否把日志摘录（camera 相关的行）存进案例，存了以后这个案例也能当评测题
     * @param keyEvidence 能证明根因的日志正则，可以为空
     */
    record SaveCase(String analysisId, String id, String title, String category, String cause, String module,
            String rootCause, String fix, String confirmedBy, String question, boolean includeLogs, List<String> keyEvidence) {
    }
}
