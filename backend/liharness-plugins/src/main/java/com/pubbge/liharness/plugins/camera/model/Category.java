package com.pubbge.liharness.plugins.camera.model;

/** 问题类型。评测集的 category 字段用这里的名字（小写）。 */
public enum Category {
    /** sensor 上电、probe、I2C 不通 */
    SENSOR,
    /** MIPI 接收错误：CSIPHY / CSID 报 lane overflow、CRC、VC/DT 不匹配等 */
    CSI_RX,
    /** 起流后没有帧：SOF freeze */
    NO_FRAME,
    /** ISP（IFE/BPS/IPE）出错：总线溢出、违例 */
    ISP,
    /** SMMU page fault 等内存访问错误 */
    MEMORY,
    /** native crash */
    CRASH,
    /** 请求超时、卡住、flush 不返回 */
    HANG,
    /** 输出 buffer 不够：消费者不还 buffer */
    BUFFER,
    /** 平台正常出帧，应用或显示侧没有把帧显示出来：渲染失败、Surface 失效、丢帧 */
    DISPLAY,
    /** 流配置不被支持 */
    CONFIG,
    /** 日志里没有足够的线索 */
    UNKNOWN;

    public String id() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }
}
