package com.pubbge.liharness.plugins.camera.parse;

import com.pubbge.liharness.plugins.camera.model.Layer;
import com.pubbge.liharness.plugins.camera.model.Level;
import com.pubbge.liharness.plugins.camera.model.Signals;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 日志原文 → 信号的规则表。规则按顺序匹配，第一条命中的生效，所以更具体的规则写在前面。
 *
 * <p>内核侧的写法来自开源的 Qualcomm camera-kernel 驱动（cam_ife_csid、cam_cci、cam_sensor、cam_req_mgr、
 * cam_smmu、vfe_bus 中 CAM_ERR/CAM_INFO 打印的文字）；用户态的写法来自 CamX/CHI 的日志格式
 * （"[级别][日志组] 文件:行号 函数() 消息"）和 AOSP cameraserver 的报错。不同版本措辞略有差异，规则尽量写宽。
 */
public final class SignalRules {

    /**
     * @param component 组件名（内核的 CAM-xxx、CamX 日志组、logcat 标签）需要匹配的正则，为 null 时不限
     * @param minLevel  最低日志级别，为 null 时不限
     * @param attrs     正则捕获组依次对应的字段名
     */
    record Rule(String signal, Set<Layer> layers, Pattern component, Level minLevel, Pattern pattern, List<String> attrs) {
    }

    private static final Set<Layer> KERNEL = Set.of(Layer.KERNEL);
    private static final Set<Layer> USER = Set.of(Layer.CAMX, Layer.CHI, Layer.FRAMEWORK, Layer.DISPLAY);
    private static final Set<Layer> APP = Set.of(Layer.OTHER, Layer.DISPLAY, Layer.FRAMEWORK);
    private static final Set<Layer> FRAMEWORK = Set.of(Layer.FRAMEWORK);

    static final List<Rule> RULES = List.of(
        // ---- CCI / sensor ----
        rule(Signals.CCI_NACK, KERNEL, null, null, "NACK ERROR(?::\\s*(0x[0-9a-fA-F]+))?", "status"),
        rule(Signals.SENSOR_ID_READ, KERNEL, null, null,
            "(?i)read id:\\s*(0x[0-9a-f]+)\\s+expected id\\s*(0x[0-9a-f]+)", "read", "expected"),
        rule(Signals.SENSOR_ID_READ, KERNEL, null, null,
            "(?i)chip id\\s*(?:0x)?([0-9a-f]+)\\s+does not match\\s*(?:0x)?([0-9a-f]+)", "read", "expected"),
        rule(Signals.SENSOR_PROBE_OK, KERNEL, null, null,
            "(?i)Probe success(?:.*?slave_addr:\\s*(0x[0-9a-f]+))?(?:.*?sensor_id:\\s*(0x[0-9a-f]+))?", "slave", "id"),
        rule(Signals.CCI_TIMEOUT, KERNEL, "CAM-CCI", null, "(?i)wait_for_completion_timeout|timed?\\s*out"),
        rule(Signals.CCI_READ_FAIL, KERNEL, "CAM-(CCI|SENSOR)", Level.WARN,
            "(?i)ERROR with Slave\\s*(0x[0-9a-f]+)|failed to read|read_words\\s*=\\s*0|cam_cci_i2c_read|i2c_read.*rc", "slave"),
        rule(Signals.SENSOR_POWER_FAIL, KERNEL, "CAM-(SENSOR|UTIL)", Level.WARN,
            "(?i)power\\s*up.*fail|clk enable failed|regulator.*fail|gpio.*fail|power_up.*failed"),
        rule(Signals.SENSOR_PROBE_FAIL, KERNEL, "CAM-SENSOR", null, "(?i)match sensor id failed|probe.*fail"),

        // ---- CSID：按驱动里的写法，先具体后笼统 ----
        rule(Signals.CSID_BACKPRESSURE, KERNEL, null, null, "(?i)TG\\s*OVER\\s*FLOW|TPG_FIFO_OVERFLOW|Backpressure from IFE"),
        rule(Signals.CSID_LANE_OVERFLOW, KERNEL, null, null,
            "(?i)lane\\s*(\\d)\\s*over\\s*flow|LANE(\\d)_FIFO_OVERFLOW|lane fifo overflow", "lane", "lane"),
        rule(Signals.CSID_VC_DT, KERNEL, null, null, "(?i)(?:UN)?MAPPED_VC_DT|vc[\\s/_-]*dt|unmapped vc"),
        rule(Signals.CSID_UNBOUNDED, KERNEL, null, null, "(?i)unbounded"),
        rule(Signals.CSID_EOT, KERNEL, null, null, "(?i)EOT_RECEPTION|EOT reception"),
        rule(Signals.CSID_CRC, KERNEL, null, null, "(?i)ERROR_CRC|\\bCRC\\b"),
        rule(Signals.CSID_ECC, KERNEL, null, null, "(?i)\\bECC\\b"),
        rule(Signals.CSID_SOF, KERNEL, null, null, "(?i)CSID.*\\bSOF received|\\bSOF received"),
        rule(Signals.CSID_EOF, KERNEL, null, null, "(?i)\\bEOF received"),
        rule(Signals.CRM_SOF_FREEZE, KERNEL, null, null, "(?i)SOF freeze"),
        rule(Signals.CSID_FATAL, KERNEL, null, Level.WARN, "(?i)CSID.*fatal|fatal.*CSID"),
        rule(Signals.CSIPHY_ERROR, KERNEL, "CAM-CSIPHY", Level.ERROR, "."),

        // ---- ISP / 内存 ----
        rule(Signals.SMMU_FAULT, KERNEL, null, null, "(?i)page\\s*fault|iommu fault|context fault"),
        rule(Signals.ISP_VIOLATION, KERNEL, "CAM-ISP", null, "(?i)violation"),
        rule(Signals.ISP_BUS_OVERFLOW, KERNEL, "CAM-ISP", null, "(?i)bus\\s*over\\s*flow|BUSIF_OVERFLOW|\\bOVERFLOW\\b"),
        rule(Signals.ICP_ERROR, KERNEL, "CAM-ICP", Level.ERROR, "."),

        // ---- CamX / CHI ----
        rule(Signals.CAMX_REQUEST_ERROR, Set.of(Layer.CAMX), null, null,
            "(?i)request id\\s*(\\d+),?\\s*error type\\s*=\\s*(\\d+)", "request", "type"),
        rule(Signals.CHI_SEMAPHORE_TIMEOUT, Set.of(Layer.CHI, Layer.CAMX), null, null,
            "(?i)WaitForSemaphore.*timed out|Semaphore timed out"),

        // ---- 框架 ----
        rule(Signals.FW_BUFFER_TIMEOUT, USER, null, null,
            "(?i)Stream (\\d+): Can't dequeue next output buffer|Can't dequeue next output buffer"
                + "|wait for output buffer return timed out|waitForFreeSlotThenRelock TIMED_OUT", "stream"),
        rule(Signals.FW_DRAIN_TIMEOUT, FRAMEWORK, null, null,
            "(?i)Error waiting to drain|waitUntilDrained.*(time|fail)|Timed out waiting for request"),
        rule(Signals.FW_HAL_DIED, FRAMEWORK, null, null,
            "(?i)DEAD_OBJECT|Broken pipe|provider.*(has )?died|HAL died"),
        rule(Signals.FW_CONFIG_UNSUPPORTED, FRAMEWORK, null, null,
            "(?i)not supported by HAL|configureStreams.*(fail|unsupported|not supported)"),
        rule(Signals.FW_SERIOUS_ERROR, USER, null, null, "(?i)serious error"),

        // ---- 应用与显示 ----
        // 丢帧的行里常带“surface invalid”，所以先匹配丢帧
        rule(Signals.APP_RENDER_DROP, APP, null, null,
            "(?i)render(?:ing)?\\s*fail|drop(?:ped|ping)?\\s+(?:a\\s+)?frame|frame\\s+dropped|skip(?:ped|ping)?\\s+frame"),
        rule(Signals.DISPLAY_SURFACE_ABANDONED, APP, null, null,
            "(?i)BufferQueue has been abandoned|surface (?:has been |was )?abandoned|Surface (?:is )?(?:invalid|released)"
                + "|surfaceDestroyed|queueBuffer.*(?:error|fail)"),

        // ---- crash ----
        rule(Signals.CRASH_FATAL_SIGNAL, Set.of(Layer.CRASH), null, null,
            "Fatal signal (\\d+) \\((\\w+)\\)(?:.*?pid \\d+ \\(([^)]+)\\))?", "signo", "signame", "process"),

        // ---- 兜底：CamX 的其他 ERROR ----
        rule(Signals.CAMX_ERROR, Set.of(Layer.CAMX, Layer.CHI), null, Level.ERROR, "."));

    private SignalRules() {
    }

    /** 命中的信号和提取的字段；没有命中时返回 null。 */
    static Match match(Layer layer, String component, Level level, String message) {
        for (Rule rule : RULES) {
            if (!rule.layers().contains(layer)) {
                continue;
            }
            if (rule.minLevel() != null && !level.atLeast(rule.minLevel())) {
                continue;
            }
            if (rule.component() != null && !rule.component().matcher(component).find()) {
                continue;
            }
            Matcher m = rule.pattern().matcher(message);
            if (m.find()) {
                Map<String, String> attrs = new LinkedHashMap<>();
                for (int i = 0; i < rule.attrs().size() && i < m.groupCount(); i++) {
                    String value = m.group(i + 1);
                    if (value != null) {
                        attrs.putIfAbsent(rule.attrs().get(i), value);
                    }
                }
                return new Match(rule.signal(), attrs);
            }
        }
        return null;
    }

    record Match(String signal, Map<String, String> attrs) {
    }

    private static Rule rule(String signal, Set<Layer> layers, String component, Level minLevel, String regex,
            String... attrs) {
        return new Rule(signal, layers, component == null ? null : Pattern.compile(component), minLevel,
            Pattern.compile(regex), List.of(attrs));
    }
}
