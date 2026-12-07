package com.pubbge.liharness.plugins.camera.agent;

import com.pubbge.liharness.plugins.camera.detect.Diagnosis;
import com.pubbge.liharness.plugins.camera.detect.Finding;
import com.pubbge.liharness.plugins.camera.model.Category;
import com.pubbge.liharness.plugins.camera.model.LogRef;
import java.util.ArrayList;
import java.util.List;

/**
 * 不经过模型，直接从检测器结论构造逻辑链：先是根因本身的日志事实，再是日志里在它之后出现、被判定为“现象”的结论
 * （请求超时、SOF freeze、HAL 断开……），最后推出结论。每一步都带检测器给出的证据行。
 * 模型不可用时用它；模型可用时它也作为参考交给分析员。
 */
final class ChainBuilder {

    /** 每一步最多引用的证据行 */
    static final int EVIDENCE_PER_STEP = 3;

    private ChainBuilder() {
    }

    static List<CameraReport.Step> build(Diagnosis diagnosis, Finding root) {
        List<CameraReport.Step> chain = new ArrayList<>();
        if (root.cause().category() == Category.DISPLAY && diagnosis.findings().stream().allMatch(f -> f == root)) {
            chain.add(new CameraReport.Step("先排除平台：内核（sensor、CSI、SOF、ISP、SMMU）、CamX/CHI、框架和 crash 的检测都没有命中，"
                + "平台侧没有出帧相关的错误", "inference", List.of(), List.of(), true));
        }
        chain.add(new CameraReport.Step("日志里看到：" + root.detail(), "observation", refs(root), List.of(), true));
        int symptoms = 0;
        for (Finding f : diagnosis.findings()) {
            if (f == root || !f.cause().symptom()) {
                continue;
            }
            String when = f.anchor() != null && root.anchor() != null && f.anchor().seq() > root.anchor().seq() ? "随后" : "同一份日志里还";
            chain.add(new CameraReport.Step(when + "出现：" + f.detail(), "observation", refs(f), List.of(), true));
            symptoms++;
        }
        String consequence = symptoms > 0 ? "后面这些现象都可以由它解释，" : "";
        chain.add(new CameraReport.Step(consequence + "因此最可能的根因是 " + root.cause().id() + "：" + root.cause().description(),
            "inference", List.of(), List.of(), true));
        return chain;
    }

    private static List<String> refs(Finding f) {
        return f.evidence().stream().limit(EVIDENCE_PER_STEP).map(LogRef::location).toList();
    }
}
