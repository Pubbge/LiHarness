package com.pubbge.liharness.plugins.camera.cases;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.System.Logger.Level;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;

/**
 * 案例库：一个目录，每个案例一个子目录。
 *
 * <pre>
 * &lt;案例库&gt;/
 *   CR-123456/
 *     case.yaml      案例卡（见 {@link CaseCard}）
 *     question.md    现象描述
 *     logs/          日志摘录：只保留 camera 相关的行，体积很小，可以提交到 git
 * </pre>
 *
 * 目录可以是一个 git 仓库，部门里共用、审核、留历史。每个案例的结构和评测题一致，案例库本身就是评测集。
 * 读取时每次都扫描目录，别人 git pull 下来的新案例立即可用。线程安全。
 */
public final class CaseLibrary {

    private static final System.Logger LOG = System.getLogger(CaseLibrary.class.getName());
    static final String CARD = "case.yaml";
    private static final String ID_PATTERN = "[A-Za-z0-9._-]{1,80}";

    private final Path root;

    public CaseLibrary(Path root) {
        this.root = root;
    }

    public Path root() {
        return root;
    }

    /** 全部案例，按 id 排序。解析失败的卡跳过并记日志。 */
    public List<CaseCard> all() {
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        List<CaseCard> cards = new ArrayList<>();
        try (Stream<Path> dirs = Files.list(root)) {
            for (Path dir : dirs.filter(d -> Files.isRegularFile(d.resolve(CARD))).sorted().toList()) {
                try {
                    Object loaded = new Yaml().load(Files.readString(dir.resolve(CARD), StandardCharsets.UTF_8));
                    if (loaded instanceof Map<?, ?> map) {
                        cards.add(CaseCard.fromYaml(map, dir.getFileName().toString()));
                    }
                } catch (IOException | RuntimeException e) {
                    LOG.log(Level.WARNING, "跳过无法解析的案例 " + dir + "：" + e.getMessage());
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("无法读取案例库 " + root, e);
        }
        return cards;
    }

    public Optional<CaseCard> find(String id) {
        return all().stream().filter(c -> c.id().equals(id)).findFirst();
    }

    /** 和案例库里的每个案例比对，返回相似的（见 {@link CaseMatcher}）。 */
    public List<CaseMatcher.Match> match(CaseSignature signature) {
        return CaseMatcher.match(signature, all());
    }

    /**
     * 保存（或覆盖同 id 的）案例。
     *
     * @param question 现象描述，可以为空
     * @param logs     日志摘录：文件名 → 行；为空时不写 logs/
     * @throws IllegalArgumentException id 不合法
     */
    public synchronized Path save(CaseCard card, String question, Map<String, List<String>> logs) throws IOException {
        if (!card.id().matches(ID_PATTERN)) {
            throw new IllegalArgumentException("案例 id 只能包含字母、数字、点、短横线和下划线：" + card.id());
        }
        Path dir = Files.createDirectories(root.resolve(card.id()));
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        options.setAllowUnicode(true);
        options.setWidth(160);
        Files.writeString(dir.resolve(CARD), new Yaml(options).dump(card.toYaml()), StandardCharsets.UTF_8);
        if (question != null && !question.isBlank()) {
            Files.writeString(dir.resolve("question.md"), question.strip() + "\n", StandardCharsets.UTF_8);
        }
        if (logs != null && !logs.isEmpty()) {
            Path logDir = dir.resolve("logs");
            deleteRecursively(logDir);
            Files.createDirectories(logDir);
            for (Map.Entry<String, List<String>> log : logs.entrySet()) {
                String name = log.getKey().replaceAll("[^A-Za-z0-9._-]", "_");
                Files.write(logDir.resolve(name), log.getValue(), StandardCharsets.UTF_8);
            }
        }
        return dir;
    }

    /** 删除一个案例目录。没有这个案例时返回 false。 */
    public synchronized boolean delete(String id) throws IOException {
        if (!id.matches(ID_PATTERN) || !Files.isRegularFile(root.resolve(id).resolve(CARD))) {
            return false;
        }
        deleteRecursively(root.resolve(id));
        return true;
    }

    private static void deleteRecursively(Path target) throws IOException {
        if (!Files.exists(target)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(target)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(p);
            }
        }
    }
}
