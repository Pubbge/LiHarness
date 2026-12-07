package com.pubbge.liharness.plugins.camera.detect;

import com.pubbge.liharness.plugins.camera.model.Category;
import java.util.List;

/**
 * 一份日志的诊断结果：按可能性排好序的结论。
 *
 * @param findings 第一条最可能是根因；现象类结论排在根因候选之后
 */
public record Diagnosis(List<Finding> findings) {

    public Diagnosis {
        findings = List.copyOf(findings);
    }

    /** 最可能的问题类型；没有任何结论时是 UNKNOWN。 */
    public Category category() {
        return findings.isEmpty() ? Category.UNKNOWN : findings.get(0).cause().category();
    }

    public List<Finding> top(int n) {
        return findings.stream().limit(n).toList();
    }
}
