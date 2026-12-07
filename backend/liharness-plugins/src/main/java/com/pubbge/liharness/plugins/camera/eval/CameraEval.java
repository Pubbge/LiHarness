package com.pubbge.liharness.plugins.camera.eval;

import com.pubbge.liharness.plugins.camera.detect.Detector;
import com.pubbge.liharness.plugins.camera.detect.Detectors;
import com.pubbge.liharness.plugins.camera.detect.Diagnoser;
import com.pubbge.liharness.plugins.camera.detect.Diagnosis;
import com.pubbge.liharness.plugins.camera.detect.Finding;
import com.pubbge.liharness.plugins.camera.model.CameraLog;
import com.pubbge.liharness.plugins.camera.model.LogRef;
import com.pubbge.liharness.plugins.camera.parse.CameraLogLoader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * 跑评测集。默认用确定性的诊断流水线（解析 → 检测器 → 排序）作答，这是不依赖模型的基线；
 * 换成 Agent 作答时传入另一个 predictor 即可，打分规则不变。
 *
 * <p>命令行：{@code java ... CameraEval <cases 目录>}，打印成绩单。
 */
public final class CameraEval {

    private CameraEval() {
    }

    public static Scorer.Report run(Path casesDir, Function<EvalCase, Prediction> predictor) throws IOException {
        List<Scorer.Score> scores = new ArrayList<>();
        for (EvalCase evalCase : EvalCase.loadAll(casesDir)) {
            scores.add(Scorer.score(evalCase, predictor.apply(evalCase)));
        }
        return new Scorer.Report(scores);
    }

    /** 确定性流水线作答。 */
    public static Function<EvalCase, Prediction> pipeline(List<? extends Detector> detectors) {
        return evalCase -> {
            try {
                Path work = Files.createTempDirectory("camera-eval-");
                CameraLog log = CameraLogLoader.load(List.of(evalCase.logs()), work);
                return predict(Diagnoser.diagnose(log, detectors));
            } catch (IOException e) {
                return new Prediction("", "", List.of(), List.of(), "读取日志失败：" + e.getMessage());
            }
        };
    }

    /** 把诊断结果转成回答：类型和模块取第一条结论，根因取前三条，证据取前三条结论的全部证据行。 */
    public static Prediction predict(Diagnosis diagnosis) {
        List<Finding> top = diagnosis.top(3);
        String module = top.isEmpty() ? "" : top.get(0).cause().module();
        List<String> evidence = top.stream().flatMap(f -> f.evidence().stream()).map(LogRef::text).toList();
        return new Prediction(diagnosis.category().id(), module, top.stream().map(f -> f.cause().id()).toList(), evidence,
            top.isEmpty() ? "" : top.get(0).detail());
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 1) {
            System.err.println("用法：CameraEval <cases 目录>");
            System.exit(2);
        }
        System.out.println(run(Path.of(args[0]), pipeline(Detectors.builtin())).render());
        System.out.println(CaseRecallEval.run(Path.of(args[0]), Detectors.builtin()).render());
    }
}
