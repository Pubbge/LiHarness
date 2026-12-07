package com.pubbge.liharness.plugins.camera.eval;

import java.util.List;

/**
 * 对一道题的回答，可以来自确定性的诊断流水线，也可以来自 Agent 的结构化报告。
 *
 * @param causes   根因分类，按可能性排序（最多看前三个）
 * @param evidence 回答引用的证据行原文
 */
public record Prediction(String category, String module, List<String> causes, List<String> evidence, String summary) {

    public Prediction {
        category = category == null ? "" : category;
        module = module == null ? "" : module;
        causes = causes == null ? List.of() : List.copyOf(causes);
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
        summary = summary == null ? "" : summary;
    }
}
