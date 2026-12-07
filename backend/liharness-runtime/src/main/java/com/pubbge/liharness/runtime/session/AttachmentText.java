package com.pubbge.liharness.runtime.session;

import com.pubbge.liharness.llm.Attachment;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * 把用户消息的附件写进发给模型的文本：文本文件附上内容（过长时截断），图片和其他二进制文件只写名字、类型和路径。
 * 图片本身另外作为 {@link com.pubbge.liharness.llm.Message#images()} 交给模型适配器。
 *
 * <p>是不是文本按内容判断而不是按扩展名：能按 UTF-8 解码且没有 NUL 字节就当作文本，源代码、日志、CSV、JSON 都能覆盖。
 */
final class AttachmentText {

    /** 每个文本附件最多附上这么多字符，再长的部分让模型自己用工具读 */
    static final int MAX_CHARS = 50_000;
    /** 判断是否文本、读取内容时最多读这么多字节 */
    private static final int MAX_READ_BYTES = 4 * MAX_CHARS;

    private AttachmentText() {
    }

    static String render(String text, List<Attachment> attachments) {
        if (attachments.isEmpty()) {
            return text;
        }
        StringBuilder out = new StringBuilder(text);
        for (Attachment attachment : attachments) {
            if (!out.isEmpty()) {
                out.append("\n\n");
            }
            out.append("<attachment name=\"").append(attachment.name()).append("\" type=\"").append(attachment.mediaType())
                .append("\" size=\"").append(attachment.size()).append("\" path=\"").append(attachment.path()).append("\">\n")
                .append(body(attachment)).append("\n</attachment>");
        }
        return out.toString();
    }

    private static String body(Attachment attachment) {
        Path path = Path.of(attachment.path());
        if (!Files.isRegularFile(path)) {
            return "（文件已经不存在）";
        }
        if (attachment.viewableImage()) {
            return "（图片）";
        }
        String content = readText(path);
        if (content == null) {
            return "（二进制文件，内容没有附上；需要时可以用工具按上面的路径处理）";
        }
        if (content.length() > MAX_CHARS || attachment.size() > MAX_READ_BYTES) {
            int cut = Math.min(content.length(), MAX_CHARS);
            return content.substring(0, cut) + "\n……（文件太长，只附上了开头 " + cut + " 个字符；其余内容请用工具按路径读取）";
        }
        return content;
    }

    /** 文件开头能按 UTF-8 解码且没有 NUL 字节时返回内容，否则返回 null。截断处的半个字符不算解码失败。 */
    private static String readText(Path path) {
        byte[] bytes;
        try (InputStream in = Files.newInputStream(path)) {
            bytes = in.readNBytes(MAX_READ_BYTES);
        } catch (IOException e) {
            return null;
        }
        for (byte b : bytes) {
            if (b == 0) {
                return null;
            }
        }
        int start = bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF ? 3 : 0;
        ByteBuffer buffer = ByteBuffer.wrap(bytes, start, bytes.length - start);
        try {
            return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(buffer)
                .toString();
        } catch (CharacterCodingException e) {
            if (bytes.length == MAX_READ_BYTES) {
                // 可能是读取上限把一个多字节字符截成了两半，去掉末尾几个字节再试一次
                for (int trim = 1; trim <= 3; trim++) {
                    try {
                        return StandardCharsets.UTF_8.newDecoder()
                            .decode(ByteBuffer.wrap(bytes, start, bytes.length - start - trim)).toString();
                    } catch (CharacterCodingException ignored) {
                        // 继续尝试
                    }
                }
            }
            return null;
        }
    }
}
