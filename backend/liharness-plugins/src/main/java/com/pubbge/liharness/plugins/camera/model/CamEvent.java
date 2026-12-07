package com.pubbge.liharness.plugins.camera.model;

import java.util.Map;

/**
 * 从一行日志识别出的 camera 事件。
 *
 * @param seq       在本次分析中的全局顺序（按文件、行号）
 * @param timeBase  时间戳基准
 * @param time      秒；timeBase 为 NONE 时为 0
 * @param layer     来自哪一层
 * @param level     日志级别
 * @param component 细分模块：内核是 CAM-ISP、CAM-SENSOR 这样的组，CamX 是日志组（CORE、ISP……），框架是 logcat 标签
 * @param function  打印这行日志的函数，识别不出时为空
 * @param signal    命中的信号代码（见 {@link Signals}），没有命中时为 null
 * @param attrs     信号规则从这一行里提取的字段，例如 sensor 的 read id / expected id
 * @param pid       logcat 的进程号，内核日志为 0
 * @param ref       原始日志位置
 */
public record CamEvent(long seq, TimeBase timeBase, double time, Layer layer, Level level, String component,
        String function, String signal, Map<String, String> attrs, int pid, LogRef ref) {

    public CamEvent {
        component = component == null ? "" : component;
        function = function == null ? "" : function;
        attrs = attrs == null ? Map.of() : Map.copyOf(attrs);
    }

    public boolean is(String signalCode) {
        return signalCode.equals(signal);
    }

    public String attr(String name) {
        return attrs.getOrDefault(name, "");
    }
}
