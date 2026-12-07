package com.pubbge.liharness.plugins.camera.detect;

import com.pubbge.liharness.plugins.camera.model.CamEvent;
import com.pubbge.liharness.plugins.camera.model.CameraLog;
import com.pubbge.liharness.plugins.camera.model.Cause;
import com.pubbge.liharness.plugins.camera.model.Signals;
import java.util.ArrayList;
import java.util.List;

/**
 * 起流后没有帧：请求管理器（cam_req_mgr）报 SOF freeze。
 *
 * <p>区分“从来没有出过帧”和“出过帧后停了”：看 freeze 之前有没有 CSID 的 SOF 打印。注意 SOF 打印默认是关的
 * （需要 ife_csid_debug 打开），没有 SOF 打印不能单独证明没有数据，所以这种情况的置信度不高。
 */
public final class FrameDetector implements Detector {

    @Override
    public String name() {
        return "frame";
    }

    @Override
    public List<Finding> detect(CameraLog log) {
        List<Finding> findings = new ArrayList<>();
        List<CamEvent> freezes = log.signal(Signals.CRM_SOF_FREEZE);
        if (freezes.isEmpty()) {
            return findings;
        }
        CamEvent freeze = freezes.get(0);
        List<CamEvent> sofBefore = log.before(freeze, Signals.CSID_SOF);
        boolean anySof = log.has(Signals.CSID_SOF);
        boolean rxErrors = log.has(Signals.CSID_LANE_OVERFLOW) || log.has(Signals.CSID_CRC) || log.has(Signals.CSID_VC_DT)
            || log.has(Signals.CSIPHY_ERROR);
        if (sofBefore.isEmpty()) {
            String note = anySof ? "" : "；日志里没有 SOF 打印，可能只是没打开 CSID 调试";
            findings.add(new Finding(Cause.SOF_FREEZE_NO_DATA,
                "SOF freeze " + freezes.size() + " 次，之前没有收到过 SOF" + note,
                rxErrors ? 0.5 : (anySof ? 0.75 : 0.65), Evidence.refs(3, freezes), freeze, name()));
        } else {
            findings.add(new Finding(Cause.SOF_FREEZE_AFTER_STREAM,
                "收到 " + sofBefore.size() + " 个 SOF 后停止，随后 SOF freeze",
                0.6, Evidence.refs(2, List.of(sofBefore.get(sofBefore.size() - 1)), freezes), freeze, name()));
        }
        return findings;
    }
}
