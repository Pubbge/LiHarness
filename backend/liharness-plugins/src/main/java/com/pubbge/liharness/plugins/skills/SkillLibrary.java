package com.pubbge.liharness.plugins.skills;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 技能目录的内容，以及安装、删除技能。skills 插件把它作为服务提供，设置页的上传、删除通过它完成，
 * 改动立即生效，不需要重启插件。线程安全。
 *
 * <p>可以安装两种文件：
 * <ul>
 *   <li>单个 Markdown：{@code SKILL.md} 或 {@code <名字>.md}，安装为 {@code <技能目录>/<名字>/SKILL.md}；</li>
 *   <li>zip 压缩包：里面每个含 SKILL.md 的文件夹（也可以 SKILL.md 就在压缩包根目录）是一个技能，
 *       文件夹里的脚本、参考资料等附带文件原样保留。</li>
 * </ul>
 * 同名技能会被替换。
 */
public final class SkillLibrary {

    /** 压缩包解压后的总大小上限 */
    static final long MAX_UNPACKED_BYTES = 20L * 1024 * 1024;
    /** 压缩包里的文件数上限 */
    static final int MAX_ENTRIES = 500;
    /** 技能名会成为目录名：只允许字母（含中文）、数字、短横线、下划线和点，且不能以点开头 */
    private static final String NAME_PATTERN = "[\\p{L}\\p{N}_-][\\p{L}\\p{N}._-]{0,63}";

    private final Path directory;
    private volatile Map<String, Skill> skills = Map.of();

    SkillLibrary(Path directory) {
        this.directory = directory;
        reload();
    }

    /** 当前全部技能，按目录名排序。 */
    public List<Skill> all() {
        return List.copyOf(skills.values());
    }

    public Optional<Skill> find(String name) {
        return Optional.ofNullable(skills.get(name));
    }

    public Path directory() {
        return directory;
    }

    /** 重新扫描技能目录，例如用户手动改了文件之后。 */
    public synchronized void reload() {
        Map<String, Skill> loaded = new LinkedHashMap<>();
        SkillFiles.load(directory).forEach(skill -> loaded.put(skill.name(), skill));
        skills = loaded;
    }

    /**
     * 安装上传的技能文件。
     *
     * @param filename 原始文件名，据扩展名判断类型
     * @return 装好的技能名
     * @throws IllegalArgumentException 文件类型不支持、内容不合规
     * @throws IOException              写入失败
     */
    public synchronized List<String> install(String filename, byte[] content) throws IOException {
        String lower = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
        List<String> installed;
        if (lower.endsWith(".zip")) {
            installed = installZip(baseName(filename), content);
        } else if (lower.endsWith(".md")) {
            installed = List.of(installMarkdown(baseName(filename), new String(content, StandardCharsets.UTF_8)));
        } else {
            throw new IllegalArgumentException("只能上传 SKILL.md、.md 文件或含 SKILL.md 的 .zip 压缩包：" + filename);
        }
        reload();
        return installed;
    }

    /**
     * 删除一个技能：目录布局删整个目录，单文件布局删那个文件。
     *
     * @return 没有这个技能时返回 false
     */
    public synchronized boolean remove(String name) throws IOException {
        Skill skill = skills.get(name);
        if (skill == null || skill.file() == null) {
            return false;
        }
        Path target = skill.directory() != null ? skill.directory() : skill.file();
        if (!target.toAbsolutePath().normalize().startsWith(directory.toAbsolutePath().normalize())) {
            throw new IllegalStateException("技能 " + name + " 不在技能目录里，拒绝删除");
        }
        deleteRecursively(target);
        reload();
        return true;
    }

    private String installMarkdown(String baseName, String text) throws IOException {
        String fallback = baseName.equalsIgnoreCase("SKILL") ? null : baseName;
        Skill skill = SkillFiles.parse(text, fallback == null ? "" : fallback);
        String name = checkedName(skill.name(), "SKILL.md 的 front matter 里需要写 name");
        Path target = directory.resolve(name);
        deleteRecursively(target);
        deleteRecursively(directory.resolve(name + ".md"));
        Files.createDirectories(target);
        Files.writeString(target.resolve(SkillFiles.SKILL_FILE), text, StandardCharsets.UTF_8);
        return name;
    }

    private List<String> installZip(String zipName, byte[] content) throws IOException {
        Map<String, byte[]> files = unzip(content);
        // 每个 SKILL.md 所在的文件夹是一个技能；嵌在另一个技能文件夹里的 SKILL.md 当作附带文件
        List<String> roots = files.keySet().stream()
            .filter(path -> path.equals(SkillFiles.SKILL_FILE) || path.endsWith("/" + SkillFiles.SKILL_FILE))
            .map(path -> path.substring(0, path.length() - SkillFiles.SKILL_FILE.length()))
            .sorted(Comparator.comparingInt(String::length))
            .toList();
        List<String> skillRoots = new ArrayList<>();
        for (String root : roots) {
            if (skillRoots.stream().noneMatch(root::startsWith)) {
                skillRoots.add(root);
            }
        }
        if (skillRoots.isEmpty()) {
            throw new IllegalArgumentException("压缩包里没有 SKILL.md");
        }
        List<String> installed = new ArrayList<>();
        for (String root : skillRoots) {
            String folder = root.isEmpty() ? zipName : lastSegment(root);
            Skill skill = SkillFiles.parse(new String(files.get(root + SkillFiles.SKILL_FILE), StandardCharsets.UTF_8), folder);
            String name = checkedName(skill.name(), "技能文件夹 " + (root.isEmpty() ? "（根目录）" : root) + " 的 SKILL.md 里需要写 name");
            if (installed.contains(name)) {
                throw new IllegalArgumentException("压缩包里有两个技能都叫 " + name);
            }
            Path target = directory.resolve(name);
            deleteRecursively(target);
            deleteRecursively(directory.resolve(name + ".md"));
            for (Map.Entry<String, byte[]> file : files.entrySet()) {
                if (file.getKey().startsWith(root)) {
                    Path destination = target.resolve(file.getKey().substring(root.length())).normalize();
                    if (!destination.startsWith(target)) {
                        throw new IllegalArgumentException("压缩包里的路径不合法：" + file.getKey());
                    }
                    Files.createDirectories(destination.getParent());
                    Files.write(destination, file.getValue());
                }
            }
            installed.add(name);
        }
        return installed;
    }

    /** 把压缩包读进内存，路径统一成 / 分隔。跳过目录、macOS 的 __MACOSX 和 ._ 文件，限制数量和总大小。 */
    private static Map<String, byte[]> unzip(byte[] content) throws IOException {
        Map<String, byte[]> files = new TreeMap<>();
        long total = 0;
        int count = 0;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(content), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                String path = entry.getName().replace('\\', '/');
                if (entry.isDirectory() || path.startsWith("__MACOSX/") || lastSegment(path).startsWith("._")
                    || lastSegment(path).equals(".DS_Store")) {
                    continue;
                }
                if (path.startsWith("/") || Stream.of(path.split("/")).anyMatch(".."::equals)) {
                    throw new IllegalArgumentException("压缩包里的路径不合法：" + path);
                }
                if (++count > MAX_ENTRIES) {
                    throw new IllegalArgumentException("压缩包里的文件超过 " + MAX_ENTRIES + " 个");
                }
                byte[] data = zip.readNBytes((int) Math.min(Integer.MAX_VALUE - 8, MAX_UNPACKED_BYTES - total + 1));
                total += data.length;
                if (total > MAX_UNPACKED_BYTES) {
                    throw new IllegalArgumentException("压缩包解压后超过 " + MAX_UNPACKED_BYTES / 1024 / 1024 + " MB");
                }
                files.put(path, data);
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (IOException e) {
            throw new IllegalArgumentException("无法读取压缩包：" + e.getMessage());
        }
        return files;
    }

    private static String checkedName(String name, String missing) {
        String trimmed = name == null ? "" : name.strip();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException(missing);
        }
        if (!trimmed.matches(NAME_PATTERN)) {
            throw new IllegalArgumentException("技能名 " + trimmed + " 不合适做目录名：只能包含字母、数字、短横线、下划线和点，最长 64 个字符");
        }
        return trimmed;
    }

    private static String baseName(String filename) {
        String name = lastSegment(filename.replace('\\', '/'));
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static String lastSegment(String path) {
        String trimmed = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        return trimmed.substring(trimmed.lastIndexOf('/') + 1);
    }

    private static void deleteRecursively(Path target) throws IOException {
        if (!Files.exists(target)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(target)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
    }
}
