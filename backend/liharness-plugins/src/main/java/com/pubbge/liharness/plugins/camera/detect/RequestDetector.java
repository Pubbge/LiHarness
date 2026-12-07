package com.pubbge.liharness.plugins.camera.detect;

import com.pubbge.liharness.plugins.camera.model.CamEvent;
import com.pubbge.liharness.plugins.camera.model.CameraLog;
import com.pubbge.liharness.plugins.camera.model.Cause;
import com.pubbge.liharness.plugins.camera.model.Signals;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 请求流转的问题：CamX 请求出错、CHI 等结果超时、框架 drain 超时、输出 buffer 耗尽、流配置不支持。
 * 前三种通常是现象，根因要往前找；buffer 耗尽和配置不支持本身就是结论。
 */
public final class RequestDetector implements Detector {

    @Override
    public String name() {
        return "request";
    }

    @Override
    public List<Finding> detect(CameraLog log) {
        List<Finding> findings = new ArrayList<>();
        List<CamEvent> requestErrors = log.signal(Signals.CAMX_REQUEST_ERROR);
        if (!requestErrors.isEmpty()) {
            Set<String> requests = new LinkedHashSet<>();
            Set<String> types = new LinkedHashSet<>();
            requestErrors.forEach(e -> {
                requests.add(e.attr("request"));
                types.add(e.attr("type"));
            });
            findings.add(new Finding(Cause.HAL_REQUEST_ERROR,
                "CamX 报告请求出错 " + requestErrors.size() + " 次，request " + summarize(requests) + "，error type " + String.join("/", types),
                0.6, Evidence.refs(3, requestErrors), requestErrors.get(0), name()));
        }
        single(findings, log, Signals.CHI_SEMAPHORE_TIMEOUT, Cause.CHI_SEMAPHORE_TIMEOUT, 0.6, "CHI 等待结果超时");
        List<CamEvent> drain = Evidence.concat(log.signal(Signals.FW_DRAIN_TIMEOUT), log.signal(Signals.FW_SERIOUS_ERROR));
        if (!drain.isEmpty()) {
            findings.add(new Finding(Cause.FRAMEWORK_DRAIN_TIMEOUT, "框架等待 HAL 超时或设备进入错误状态 " + drain.size() + " 次",
                0.55, Evidence.refs(3, drain), drain.get(0), name()));
        }
        List<CamEvent> buffers = log.signal(Signals.FW_BUFFER_TIMEOUT);
        if (!buffers.isEmpty()) {
            Set<String> streams = new LinkedHashSet<>();
            buffers.forEach(e -> {
                if (!e.attr("stream").isEmpty()) {
                    streams.add(e.attr("stream"));
                }
            });
            findings.add(new Finding(Cause.CONSUMER_BUFFER_STARVATION,
                "拿不到空闲输出 buffer " + buffers.size() + " 次" + (streams.isEmpty() ? "" : "，stream " + String.join("/", streams)),
                Evidence.repeated(0.7, buffers.size()), Evidence.refs(3, buffers), buffers.get(0), name()));
        }
        single(findings, log, Signals.FW_CONFIG_UNSUPPORTED, Cause.STREAM_CONFIG_UNSUPPORTED, 0.8, "流配置不被 HAL 支持");
        return findings;
    }

    private void single(List<Finding> findings, CameraLog log, String signal, Cause cause, double confidence, String what) {
        List<CamEvent> events = log.signal(signal);
        if (!events.isEmpty()) {
            findings.add(new Finding(cause, what + " " + events.size() + " 次", Evidence.repeated(confidence, events.size()),
                Evidence.refs(3, events), events.get(0), name()));
        }
    }

    private static String summarize(Set<String> values) {
        List<String> list = new ArrayList<>(values);
        return list.size() <= 5 ? String.join("/", list) : String.join("/", list.subList(0, 5)) + " 等 " + list.size() + " 个";
    }
}
