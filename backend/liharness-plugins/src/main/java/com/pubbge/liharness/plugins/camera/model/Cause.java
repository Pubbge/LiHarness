package com.pubbge.liharness.plugins.camera.model;

import java.util.List;
import java.util.Locale;

/**
 * 根因分类：每一项是 Camera 组排查时常用的一个结论，带上它属于哪类问题、落在哪个模块、怎么进一步确认。
 * 评测集的 cause 字段用这里的名字（小写）。
 *
 * <p>symptom 为 true 的是“现象”而不是根因：例如请求超时、HAL 进程死掉，通常是前面某个错误的后果。
 * 排序时同一份日志里有真正的根因候选时，它们会被排到后面。
 */
public enum Cause {

    SENSOR_I2C_NO_ACK(Category.SENSOR, "kernel/cam_sensor_module/cam_cci", false,
        "sensor 不应答 I2C（NACK，读回 0）：上电时序或复位脚、供电、slave 地址、排线和连接器",
        List.of("核对 dtsi 里的上电时序（regulator、clk、reset/standby GPIO）与 sensor 规格书一致",
            "确认 slave 地址（7 位还是 8 位写法）和 CCI master/cci-device 配置",
            "示波器量 MCLK、SCL/SDA 和各路电源，确认上电后 sensor 确实被拉起")),
    SENSOR_ID_MISMATCH(Category.SENSOR, "kernel/cam_sensor_module/cam_sensor", false,
        "能读到 sensor id，但和配置的不一致：模组型号不对、id 寄存器地址或数据宽度配置错误",
        List.of("核对 sensor 驱动 XML/模组配置里的 sensor_id、id 寄存器地址、数据宽度和掩码",
            "确认贴的是不是另一个型号或另一家供应商的模组")),
    SENSOR_POWER_UP_FAIL(Category.SENSOR, "kernel/cam_sensor_module/cam_sensor_utils", false,
        "sensor 上电失败：时钟、regulator 或 GPIO 申请/使能失败",
        List.of("看失败前一行是哪一路资源（clk / regulator / gpio），对照 dtsi 节点名",
            "确认对应 regulator 没有被其他驱动独占，电压范围配置正确")),
    CSI_LANE_OVERFLOW(Category.CSI_RX, "kernel/cam_isp/ife_csid", false,
        "CSID lane FIFO overflow：lane 之间有 skew、实际数据比配置的少，或者 CSID 时钟太低",
        List.of("核对 sensor 输出的 lane 数、数据率与 CSIPHY/CSID 配置一致",
            "检查 CSID 时钟投票是否满足该模式的像素率",
            "打开 CSIPHY 调试，确认 settle count 与数据率匹配")),
    CSI_CRC_ECC(Category.CSI_RX, "kernel/cam_sensor_module/cam_csiphy", false,
        "MIPI 包 CRC/ECC/EOT 错误：信号完整性或 settle count 配置问题",
        List.of("核对 CSIPHY settle count 与 sensor 的 MIPI 数据率",
            "降低数据率或换排线对比，排除硬件信号问题")),
    CSI_VC_DT_MISMATCH(Category.CSI_RX, "kernel/cam_isp/ife_csid", false,
        "收到的 VC/DT 没有被映射：sensor 实际输出的 virtual channel 或 data type 和配置不一致",
        List.of("对比 sensor 模式寄存器里的 VC/DT 与 CamX 流配置（如 RAW10 对应 DT 0x2B）",
            "多路输出（PDAF、HDR）时确认每一路的 VC/DT 都已配置")),
    CSI_FRAME_SIZE_MISMATCH(Category.CSI_RX, "kernel/cam_isp/ife_csid", false,
        "帧尺寸与配置不符（unbounded frame 等）：sensor 输出的宽高/行数与 CSID 配置不一致",
        List.of("核对 sensor 当前模式的输出宽高和 CamX 配置的输入尺寸",
            "确认切换模式时 sensor 寄存器确实写入成功")),
    CSID_BACKPRESSURE(Category.ISP, "kernel/cam_isp/ife_csid", false,
        "CSID 收到来自 IFE 的反压：IFE 处理不过来，通常是 IFE 时钟或总线带宽投票不足",
        List.of("检查 IFE 时钟和 AXI 带宽投票是否覆盖当前分辨率和帧率",
            "看同一时刻是否有其他相机或高负载用例在抢带宽")),
    SOF_FREEZE_NO_DATA(Category.NO_FRAME, "kernel/cam_req_mgr", false,
        "起流后一直没有 SOF：sensor 没有真正开始输出，或者 MIPI 数据没有到达 CSID",
        List.of("确认 stream on 寄存器序列已写入、sensor 在输出（量 MIPI 时钟）",
            "打开 CSID 调试 echo 0xf > /sys/kernel/debug/camera_ife/ife_csid_debug，看有没有 SOF/SOT",
            "核对 CSIPHY 的 lane 映射和 combo/split 模式配置")),
    SOF_FREEZE_AFTER_STREAM(Category.NO_FRAME, "kernel/cam_req_mgr", true,
        "出过帧以后 SOF 停了：sensor 中途停止输出，或者 ISP 出错后停流",
        List.of("看 SOF freeze 之前最后一个错误是什么，它更可能是根因",
            "确认这段时间有没有切模式、改曝光帧长导致帧间隔超过超时阈值")),
    ISP_BUS_OVERFLOW(Category.ISP, "kernel/cam_isp/vfe_bus", false,
        "IFE 写总线溢出：写出带宽不够，通常是 AXI 带宽或时钟投票不足",
        List.of("检查该用例的 AXI 带宽和 IFE 时钟投票", "对比降低分辨率/帧率后是否消失")),
    ISP_BUS_VIOLATION(Category.ISP, "kernel/cam_isp/vfe_bus", false,
        "IFE 输出违例：输出端口的尺寸、格式、stride 或 UBWC 配置与实际数据不符",
        List.of("看违例的是哪个输出端口（日志里会打印端口名）", "核对该端口 buffer 的宽高、格式、stride 配置")),
    SMMU_PAGE_FAULT(Category.MEMORY, "kernel/cam_smmu", false,
        "SMMU page fault：硬件访问了没有映射的地址，常见是 buffer 已释放还在用，或者 buffer 比硬件要写的小",
        List.of("用 page fault 打印的 iova 找到最近的 buffer 和端口",
            "核对该 buffer 的大小与硬件按配置要写的大小", "检查 flush/停流时 buffer 释放的先后顺序")),
    NATIVE_CRASH(Category.CRASH, "vendor/camx", false,
        "camera 进程 native crash",
        List.of("用符号表把 crash 栈还原到源码行（addr2line / ndk-stack）",
            "看 abort message 和第一帧 camera 库的函数，结合崩溃前的错误日志判断触发条件")),
    HAL_DIED(Category.CRASH, "vendor/camx", true,
        "camera HAL 进程死了（框架看到 DEAD_OBJECT / Broken pipe）",
        List.of("找同一时间的 tombstone 或 crash 日志", "排查是不是被 lmkd 或 watchdog 杀掉")),
    HAL_REQUEST_ERROR(Category.HANG, "vendor/camx/core", true,
        "CamX 报告请求出错（CSL 错误消息），后续可能 flush 或超时",
        List.of("请求出错之前内核侧的第一个错误通常就是原因", "按 request id 在内核日志里找对应帧的错误")),
    CHI_SEMAPHORE_TIMEOUT(Category.HANG, "vendor/chi-cdk", true,
        "CHI 等待结果超时：某个请求的结果迟迟没有回来",
        List.of("找超时前最后完成的 request，以及之后卡住的是哪个 pipeline/node", "看同时间内核是否有 SOF freeze 或 ISP 错误")),
    FRAMEWORK_DRAIN_TIMEOUT(Category.HANG, "frameworks/av/camera", true,
        "框架等待 HAL 清空请求超时（waitUntilDrained），设备进入错误状态",
        List.of("确认 HAL 侧是否还有未返回的请求，结合 CamX/内核日志找卡住的位置")),
    CONSUMER_BUFFER_STARVATION(Category.BUFFER, "frameworks/av/camera", false,
        "输出流拿不到空闲 buffer：消费者（应用或编码器）没有及时归还 buffer",
        List.of("看是哪个 stream 的 buffer 耗尽，以及它的消费者（ImageReader/Surface）是谁",
            "确认应用侧 Image 用完是否调用了 close()")),
    APP_RENDER_DROP(Category.DISPLAY, "app / frameworks/native (SurfaceFlinger)", false,
        "平台正常返回了帧，但应用或显示侧没有显示：Surface 已销毁或失效、BufferQueue 被 abandon、渲染失败丢帧",
        List.of("确认 HAL 在问题时段是否持续返回结果（CamX ProcessResults / 框架 onCaptureCompleted），排除平台问题",
            "看应用生命周期（onPause/onResume、surfaceDestroyed/surfaceCreated）与预览 Surface 的重建时机",
            "确认 Surface 失效后应用是否停止或重新下发 repeating request")),
    STREAM_CONFIG_UNSUPPORTED(Category.CONFIG, "vendor/chi-cdk/usecase", false,
        "请求的流组合 HAL 不支持（configureStreams 失败）",
        List.of("列出请求的各路流（尺寸、格式、用途），与 CHI usecase 选择逻辑和静态能力对比")),
    UNKNOWN(Category.UNKNOWN, "", false,
        "日志里没有找到能定位问题的错误",
        List.of("复现时打开 CamX 日志：camxoverridesettings.txt 设置 logWarningMask/logInfoMask",
            "内核打开对应模块日志：echo <掩码> > /sys/module/camera/parameters/debug_mdl（各平台路径不同）",
            "抓取完整 bugreport，包含复现时刻前后至少 30 秒"));

    private final Category category;
    private final String module;
    private final boolean symptom;
    private final String description;
    private final List<String> nextSteps;

    Cause(Category category, String module, boolean symptom, String description, List<String> nextSteps) {
        this.category = category;
        this.module = module;
        this.symptom = symptom;
        this.description = description;
        this.nextSteps = nextSteps;
    }

    public Category category() {
        return category;
    }

    /** 根因通常所在的代码位置（以开源 camera-kernel 和 CamX/CHI 的目录划分为准）。 */
    public String module() {
        return module;
    }

    /** 是现象而不是根因。 */
    public boolean symptom() {
        return symptom;
    }

    public String description() {
        return description;
    }

    public List<String> nextSteps() {
        return nextSteps;
    }

    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** 按评测集里的写法（大小写都可以）找到对应项。 */
    public static Cause parse(String id) {
        return valueOf(id.strip().toUpperCase(Locale.ROOT));
    }
}
