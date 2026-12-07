package com.pubbge.liharness.plugins.camera.parse;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.pubbge.liharness.plugins.camera.model.CameraLog;
import com.pubbge.liharness.plugins.camera.model.LogFile;
import com.pubbge.liharness.plugins.camera.model.LogKind;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LogFileFilterTest {

    @TempDir
    Path dir;

    @Test
    void classifiesByFileName() {
        LogFileFilter filter = LogFileFilter.defaultFilter();
        assertEquals(LogKind.CAMERA, filter.classify("logs/cam_log_20261207.txt"));
        assertEquals(LogKind.MAIN, filter.classify("main_log.3"));
        assertEquals(LogKind.KERNEL, filter.classify("a/b/kernel_log.gz"));
        assertEquals(LogKind.CRASH, filter.classify("tombstone_07"));
        assertEquals(LogKind.OTHER, filter.classify("radio_log"));
    }

    @Test
    void picksMatchingFilesFromDirectoryInNaturalOrder() throws IOException {
        Path logs = Files.createDirectories(dir.resolve("logs"));
        for (String name : List.of("main_log.10", "main_log.2", "cam_log", "radio_log", "events_log")) {
            Files.writeString(logs.resolve(name), "x\n");
        }
        try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(logs.resolve("kernel_log.gz")))) {
            out.write("[ 1.0] CAM_ERR: CAM-CRM: f: 1 SOF freeze for session 1\n".getBytes(StandardCharsets.UTF_8));
        }

        CameraLog log = CameraLogLoader.load(List.of(logs), Files.createDirectories(dir.resolve("work")));

        assertEquals(List.of("logs/cam_log", "logs/main_log.2", "logs/main_log.10", "logs/kernel_log"),
            log.files().stream().map(LogFile::name).toList());
        assertEquals(1, log.events().size());
    }

    @Test
    void readsEverythingWhenNoNameMatchesAndHonorsCustomRules() throws IOException {
        Path logs = Files.createDirectories(dir.resolve("export"));
        Files.writeString(logs.resolve("a.txt"), "x\n");
        Files.writeString(logs.resolve("b.txt"), "x\n");
        Path work = Files.createDirectories(dir.resolve("work"));

        assertEquals(2, CameraLogLoader.load(List.of(logs), work).files().size());

        LogFileFilter custom = new LogFileFilter(Map.of(LogKind.CAMERA, List.of("a*")));
        assertEquals(List.of("export/a.txt"),
            CameraLogLoader.load(List.of(logs), work, custom).files().stream().map(LogFile::name).toList());
    }
}
