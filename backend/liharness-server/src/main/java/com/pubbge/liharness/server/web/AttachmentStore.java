package com.pubbge.liharness.server.web;

import com.pubbge.liharness.llm.Attachment;
import com.pubbge.liharness.server.ServerProperties;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLConnection;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.springframework.stereotype.Component;

/**
 * 聊天附件的存放处：{@code <数据目录>/attachments/<id>/<原文件名>}。每个附件一个目录，原文件名保持不变，
 * 模型和工具看到的路径就是用户熟悉的名字。
 *
 * <p>附件先上传、拿到 id，发消息时再引用 id，所以还没有会话时也能先选文件。
 */
@Component
class AttachmentStore {

    /** 浏览器没给出类型、JDK 也认不出来时，按扩展名补上常见类型；图片类型决定了能不能发给看图模型 */
    private static final Map<String, String> TYPES = Map.ofEntries(
        Map.entry("png", "image/png"), Map.entry("jpg", "image/jpeg"), Map.entry("jpeg", "image/jpeg"),
        Map.entry("gif", "image/gif"), Map.entry("webp", "image/webp"), Map.entry("pdf", "application/pdf"),
        Map.entry("md", "text/markdown"), Map.entry("txt", "text/plain"), Map.entry("csv", "text/csv"),
        Map.entry("json", "application/json"), Map.entry("yaml", "application/yaml"), Map.entry("yml", "application/yaml"),
        Map.entry("log", "text/plain"));

    private final Path root;

    AttachmentStore(ServerProperties properties) {
        this.root = properties.dataDir().resolve("attachments");
    }

    /**
     * 保存一个上传的文件。
     *
     * @param declaredType 浏览器给出的媒体类型，可以为 null
     */
    Attachment save(String originalName, String declaredType, long size, InputStream content) throws IOException {
        String name = safeName(originalName);
        String id = UUID.randomUUID().toString();
        Path directory = Files.createDirectories(root.resolve(id));
        Path file = directory.resolve(name);
        Files.copy(content, file, StandardCopyOption.REPLACE_EXISTING);
        return new Attachment(id, name, mediaType(name, declaredType), Files.size(file), file.toAbsolutePath().toString());
    }

    /** 按 id 找回附件；id 不合法或文件已被删除时返回空。 */
    Optional<Attachment> find(String id) {
        if (id == null || !id.matches("[0-9a-f-]{36}")) {
            return Optional.empty();
        }
        Path directory = root.resolve(id);
        if (!Files.isDirectory(directory)) {
            return Optional.empty();
        }
        try (Stream<Path> files = Files.list(directory)) {
            return files.filter(Files::isRegularFile).findFirst().map(file -> {
                String name = file.getFileName().toString();
                try {
                    return new Attachment(id, name, mediaType(name, null), Files.size(file), file.toAbsolutePath().toString());
                } catch (IOException e) {
                    return null;
                }
            });
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    /** 删除一个附件。已经发出去的消息引用它时，模型之后会看到“文件已经不存在”。 */
    boolean delete(String id) throws IOException {
        if (find(id).isEmpty()) {
            return false;
        }
        try (Stream<Path> paths = Files.walk(root.resolve(id))) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
        return true;
    }

    /** 去掉路径部分和文件系统不允许的字符，过长时保留扩展名截断。 */
    static String safeName(String original) {
        String name = original == null ? "" : original.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1)
            .replaceAll("[\\p{Cntrl}:*?\"<>|]", "_")
            .strip();
        if (name.isEmpty() || name.equals(".") || name.equals("..")) {
            name = "file";
        }
        if (name.length() > 120) {
            int dot = name.lastIndexOf('.');
            String extension = dot > 0 && name.length() - dot <= 10 ? name.substring(dot) : "";
            name = name.substring(0, 120 - extension.length()) + extension;
        }
        return name;
    }

    private static String mediaType(String name, String declared) {
        int dot = name.lastIndexOf('.');
        String extension = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
        if (TYPES.containsKey(extension)) {
            return TYPES.get(extension);
        }
        if (declared != null && !declared.isBlank() && !declared.equals("application/octet-stream")) {
            return declared;
        }
        String guessed = URLConnection.guessContentTypeFromName(name);
        return guessed == null ? "application/octet-stream" : guessed;
    }
}
