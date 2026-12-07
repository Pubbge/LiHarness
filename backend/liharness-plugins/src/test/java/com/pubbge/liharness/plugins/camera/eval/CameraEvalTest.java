package com.pubbge.liharness.plugins.camera.eval;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.pubbge.liharness.plugins.camera.detect.Detectors;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * 用仓库里的评测集回归：确定性流水线的成绩不能低于门槛。改了规则或检测器之后分数掉了，这个测试会失败。
 *
 * <p>注意 eval/camera/cases 里现在是按公开日志格式构造的样例题，只能保证流水线没有退化；
 * 真实准确率要用部门的历史 bug 做评测集来衡量。
 */
class CameraEvalTest {

    /**
     * 评测集目录。Maven 运行测试时的工作目录是模块目录，默认用仓库根目录下的样例题；
     * 换成自己的题目：-Dcamera.eval.cases=/path/to/cases
     */
    private static final Path CASES = Path.of(System.getProperty("camera.eval.cases", "../../eval/camera/cases"));
    static final double THRESHOLD = 0.7;

    @Test
    void pipelineMeetsThreshold() throws IOException {
        if (!Files.isDirectory(CASES)) {
            return;
        }
        Scorer.Report report = CameraEval.run(CASES, CameraEval.pipeline(Detectors.builtin()));
        System.out.println(report.render());
        assertTrue(report.rate(Scorer.Score::category) >= THRESHOLD, report.render());
        assertTrue(report.rate(Scorer.Score::causeTop3) >= THRESHOLD, report.render());
    }
}
