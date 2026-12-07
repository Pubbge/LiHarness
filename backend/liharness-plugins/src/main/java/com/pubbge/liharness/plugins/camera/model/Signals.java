package com.pubbge.liharness.plugins.camera.model;

/**
 * 信号代码：一行日志在 camera 语义上“说明了什么”。由 {@code SignalRules} 按日志原文识别，检测器只看信号，不再看原文。
 * 按“层.含义”命名。
 */
public final class Signals {

    // ---- 内核：sensor 与 CCI（I2C） ----
    public static final String CCI_NACK = "cci.nack";
    public static final String CCI_READ_FAIL = "cci.read_fail";
    public static final String CCI_TIMEOUT = "cci.timeout";
    public static final String SENSOR_ID_READ = "sensor.id_read";
    public static final String SENSOR_PROBE_OK = "sensor.probe_ok";
    public static final String SENSOR_PROBE_FAIL = "sensor.probe_fail";
    public static final String SENSOR_POWER_FAIL = "sensor.power_fail";

    // ---- 内核：CSIPHY / CSID（MIPI 接收） ----
    public static final String CSID_LANE_OVERFLOW = "csid.lane_overflow";
    public static final String CSID_CRC = "csid.crc";
    public static final String CSID_ECC = "csid.ecc";
    public static final String CSID_EOT = "csid.eot";
    public static final String CSID_VC_DT = "csid.vc_dt";
    public static final String CSID_UNBOUNDED = "csid.unbounded";
    public static final String CSID_BACKPRESSURE = "csid.backpressure";
    public static final String CSID_FATAL = "csid.fatal";
    public static final String CSID_SOF = "csid.sof";
    public static final String CSID_EOF = "csid.eof";
    public static final String CSIPHY_ERROR = "csiphy.error";

    // ---- 内核：请求管理与 ISP ----
    public static final String CRM_SOF_FREEZE = "crm.sof_freeze";
    public static final String ISP_BUS_OVERFLOW = "isp.bus_overflow";
    public static final String ISP_VIOLATION = "isp.violation";
    public static final String SMMU_FAULT = "smmu.fault";
    public static final String ICP_ERROR = "icp.error";

    // ---- 用户态：CamX / CHI ----
    public static final String CAMX_REQUEST_ERROR = "camx.request_error";
    public static final String CAMX_ERROR = "camx.error";
    public static final String CHI_SEMAPHORE_TIMEOUT = "chi.semaphore_timeout";

    // ---- Android 相机框架 ----
    public static final String FW_DRAIN_TIMEOUT = "fw.drain_timeout";
    public static final String FW_SERIOUS_ERROR = "fw.serious_error";
    public static final String FW_HAL_DIED = "fw.hal_died";
    public static final String FW_BUFFER_TIMEOUT = "fw.buffer_timeout";
    public static final String FW_CONFIG_UNSUPPORTED = "fw.config_unsupported";

    // ---- 应用与显示 ----
    public static final String DISPLAY_SURFACE_ABANDONED = "display.surface_abandoned";
    public static final String APP_RENDER_DROP = "app.render_drop";

    // ---- crash ----
    public static final String CRASH_FATAL_SIGNAL = "crash.fatal_signal";

    private Signals() {
    }
}
