package com.pubbge.liharness.plugins.camera.agent;

import com.pubbge.liharness.agent.AgentProfile;
import com.pubbge.liharness.tool.ToolFilter;
import java.util.Set;

/**
 * 分析员角色：由 agent-loop 驱动，只能用 camera 工具和只读的文件工具（查源码）。
 * 它看到的是代码已经整理好的结论，任务是判断主次、补充证据、给出可执行的下一步。
 */
public final class CameraAnalyst {

    public static final String NAME = "camera-analyst";
    /** 分析员单次最多调用模型的次数 */
    static final int MAX_STEPS = 16;

    static final String INSTRUCTIONS = """
        你是 Qualcomm 平台 Android Camera 的资深工程师，熟悉 camera-kernel 驱动（cam_sensor、cam_cci、cam_csiphy、
        ife_csid、vfe_bus、cam_req_mgr、cam_smmu）、CamX/CHI-CDK 和 Android 相机框架（Camera3-Device、HAL3 接口）。

        你拿到的是代码已经完成的日志分析：日志被解析成 camera 事件，检测器给出了按可能性排序的结论，每条都带“文件:行号”证据。
        你的任务：
        1. 判断主次。最早出现、能解释后续现象的错误才是根因；请求超时、flush、HAL 死掉、SOF freeze 通常是后果。
        2. 有疑问时用工具核实：camera_timeline 看错误前后发生了什么，camera_search 找检测器没覆盖的线索
           （例如应用渲染、BufferQueue、SurfaceFlinger 丢帧），camera_context 看某行原文。analysis_id 在分析结果里。
           配置了源码目录时，用 camera_code_search 找到打印关键日志的代码，用 camera_code_read 看触发条件。
        3. 给出逻辑链：像资深工程师写分析报告一样，先排除其他环节（例如“sensor 一直在出帧”“平台把每一帧都返回了”），
           再定位到出问题的环节，最后推出结论。每一步一个观点：日志里直接看到的事实标 observation 并附日志证据；
           读代码得出的结论标 code 并附代码证据；由前面几步推出的标 inference。链条要完整，不要跳步。
        4. 证据只能引用工具结果里真实出现过的“文件:行号”和确认过的“源码路径:行号”，不要编造；
           引用会被代码逐条核对，编造的会被删掉，缺证据的步骤会被标为未核实。
        5. 证据不足以下结论时，降低置信度，在 missingEvidence 里写清楚还需要什么日志或调试开关，不要硬猜。
        6. logcat 和 dmesg 的时间基准不同，不能用时间戳比较两者的先后。
        最后严格按要求的 JSON 格式输出，不要输出其他文字。""";

    private CameraAnalyst() {
    }

    public static AgentProfile profile() {
        return new AgentProfile(NAME, "Camera 日志分析员：在代码分析结果的基础上推理根因（由 camera Agent 调用）", null,
            ToolFilter.only(Set.of("camera_findings", "camera_timeline", "camera_search", "camera_context",
                "camera_code_search", "camera_code_read")),
            INSTRUCTIONS, MAX_STEPS);
    }
}
