package com.pubbge.liharness.plugins.skills;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SkillLibraryTest {

    @TempDir
    Path dir;

    @Test
    void installsZippedSkillFolderWithResources() throws IOException {
        SkillLibrary library = new SkillLibrary(dir);
        List<String> installed = library.install("pdf-tools.zip", zip(
            "pdf-tools/SKILL.md", "---\nname: pdf\ndescription: 处理 PDF\ntriggers: pdf\n---\n正文",
            "pdf-tools/scripts/extract.py", "print(1)",
            "__MACOSX/pdf-tools/._SKILL.md", "垃圾"));

        assertEquals(List.of("pdf"), installed);
        Skill skill = library.find("pdf").orElseThrow();
        assertEquals(List.of("scripts/extract.py"), skill.resources());
        assertTrue(Files.isRegularFile(dir.resolve("pdf/scripts/extract.py")));
        assertFalse(Files.exists(dir.resolve("__MACOSX")));
    }

    @Test
    void installsMarkdownAndReplacesSameName() throws IOException {
        SkillLibrary library = new SkillLibrary(dir);
        library.install("SKILL.md", "---\nname: report\n---\n旧".getBytes(StandardCharsets.UTF_8));
        library.install("report.md", "---\nname: report\n---\n新".getBytes(StandardCharsets.UTF_8));

        assertEquals(1, library.all().size());
        assertEquals("新", library.find("report").orElseThrow().body());
    }

    @Test
    void rejectsUnsafeOrIncompleteUploads() throws IOException {
        SkillLibrary library = new SkillLibrary(dir);
        assertThrows(IllegalArgumentException.class, () -> library.install("evil.zip", zip("../SKILL.md", "x")));
        assertThrows(IllegalArgumentException.class, () -> library.install("empty.zip", zip("readme.txt", "x")));
        assertThrows(IllegalArgumentException.class, () -> library.install("SKILL.md", "没有 front matter".getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalArgumentException.class, () -> library.install("tool.exe", new byte[1]));
        assertTrue(library.all().isEmpty());
    }

    @Test
    void removesSkillDirectory() throws IOException {
        SkillLibrary library = new SkillLibrary(dir);
        library.install("a.zip", zip("a/SKILL.md", "---\nname: a\n---\n", "a/ref.md", "r"));

        assertTrue(library.remove("a"));
        assertFalse(library.remove("a"));
        assertFalse(Files.exists(dir.resolve("a")));
    }

    private static byte[] zip(String... pathsAndContents) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (int i = 0; i < pathsAndContents.length; i += 2) {
                zip.putNextEntry(new ZipEntry(pathsAndContents[i]));
                zip.write(pathsAndContents[i + 1].getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }
}
