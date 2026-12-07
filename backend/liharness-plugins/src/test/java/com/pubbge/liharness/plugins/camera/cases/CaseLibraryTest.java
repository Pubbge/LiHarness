package com.pubbge.liharness.plugins.camera.cases;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.pubbge.liharness.plugins.camera.eval.EvalCase;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CaseLibraryTest {

    @TempDir
    Path dir;

    @Test
    void savesLoadsAndDoublesAsEvalCase() throws IOException {
        CaseLibrary library = new CaseLibrary(dir);
        CaseSignature signature = new CaseSignature(Set.of("csid.lane_overflow"), "csi_lane_overflow",
            Map.of("csid", "1"), List.of("CSID:1 RX_ERROR_LANE1_FIFO_OVERFLOW"));
        CaseCard card = new CaseCard("CR-1", "4K60 卡住", "csi_rx", "csi_lane_overflow", "kernel/cam_isp/ife_csid",
            "CSID 时钟太低", "https://gerrit/c/1", "张三", "2026-12-07", List.of("LANE1_FIFO_OVERFLOW"), signature);

        library.save(card, "录像卡住", Map.of("dmesg.txt", List.of("[ 1.0] CAM_ERR: CAM-ISP: f: 1 CSID:1 RX_ERROR_LANE1_FIFO_OVERFLOW")));

        CaseCard loaded = library.find("CR-1").orElseThrow();
        assertEquals(card, loaded);
        List<EvalCase> asEval = EvalCase.loadAll(dir);
        assertEquals(1, asEval.size());
        assertEquals("csi_lane_overflow", asEval.get(0).answer().cause());
        assertEquals("录像卡住", asEval.get(0).question());

        assertTrue(library.delete("CR-1"));
        assertFalse(library.delete("CR-1"));
        assertTrue(library.all().isEmpty());
    }

    @Test
    void rejectsUnsafeIds() {
        CaseLibrary library = new CaseLibrary(dir);
        CaseCard card = new CaseCard("../x", "", "", "", "", "", "", "", "", List.of(), null);
        assertThrows(IllegalArgumentException.class, () -> library.save(card, "", Map.of()));
        assertFalse(Files.exists(dir.resolve("x")));
    }
}
