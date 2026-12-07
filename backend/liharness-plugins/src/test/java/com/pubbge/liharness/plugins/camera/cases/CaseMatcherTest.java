package com.pubbge.liharness.plugins.camera.cases;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CaseMatcherTest {

    private static final CaseSignature LANE_OVERFLOW = new CaseSignature(
        Set.of("csid.lane_overflow", "csid.fatal", "crm.sof_freeze", "chi.semaphore_timeout"), "csi_lane_overflow",
        Map.of("csid", "1", "lane", "1"),
        List.of("[  110.300000] CAM_ERR: CAM-ISP: cam_ife_csid_irq: 4990 CSID:1 RX_ERROR_LANE1_FIFO_OVERFLOW: Skew/Less Data"));

    @Test
    void sameProblemOnAnotherDeviceMatches() {
        // 时间戳、行号、CSID 编号不同，问题相同
        CaseSignature query = new CaseSignature(Set.of("csid.lane_overflow", "crm.sof_freeze", "fw.drain_timeout"),
            "csi_lane_overflow", Map.of("csid", "2", "lane", "1"),
            List.of("[ 52.10] CAM_ERR: CAM-ISP: cam_ife_csid_irq: 5012 CSID:2 RX_ERROR_LANE1_FIFO_OVERFLOW: Skew/Less Data"));

        List<CaseMatcher.Match> matches = CaseMatcher.match(query, List.of(
            CaseMatcher.cardOf("CR-1", "csi_lane_overflow", LANE_OVERFLOW),
            CaseMatcher.cardOf("CR-2", "sof_freeze_no_data", new CaseSignature(Set.of("crm.sof_freeze"), "sof_freeze_no_data",
                Map.of(), List.of("[ 1.0] CAM_ERR: CAM-CRM: __cam_req_mgr_process_sof_freeze: 1800 SOF freeze for session 1")))));

        assertEquals(1, matches.size());
        assertEquals("CR-1", matches.get(0).card().id());
        assertTrue(matches.get(0).reasons().stream().anyMatch(r -> r.contains("首要错误相同")));
        assertTrue(matches.get(0).reasons().stream().anyMatch(r -> r.contains("csid 2 ≠ 1")));
    }

    @Test
    void sharedSymptomsAloneDoNotMatch() {
        // 只有超时、SOF freeze 这类现象相同，根因不同
        CaseSignature query = new CaseSignature(Set.of("crm.sof_freeze", "chi.semaphore_timeout", "isp.bus_overflow"),
            "isp_bus_overflow", Map.of("isp_port", "rdi# bus overflow"), List.of("CAM_INFO: CAM-ISP: x: 1 RDI0 bus overflow"));

        assertTrue(CaseMatcher.match(query, List.of(CaseMatcher.cardOf("CR-1", "csi_lane_overflow", LANE_OVERFLOW))).isEmpty());
    }

    @Test
    void normalizationIgnoresTimestampsAndNumbers() {
        assertEquals(CaseSignature.normalize("[ 7.758405] CAM_WARN: CAM-SENSOR: cam_sensor_match_id: 811 read id: 0x0 expected id 0x577:"),
            CaseSignature.normalize("[ 98.327864] CAM_WARN: CAM-SENSOR: cam_sensor_match_id: 774 read id: 0x0 expected id 0x4308:"));
    }
}
