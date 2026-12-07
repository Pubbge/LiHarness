package com.pubbge.liharness.llm;

import java.util.Locale;

/**
 * 用户随消息上传的一个文件。文件本身保存在数据目录里，会话日志只记录它的元数据和位置。
 *
 * @param id        上传时分配的 id
 * @param name      原始文件名
 * @param mediaType 媒体类型，例如 {@code text/plain}、{@code image/png}；识别不了时是 {@code application/octet-stream}
 * @param size      字节数
 * @param path      文件在本机的绝对路径
 */
public record Attachment(String id, String name, String mediaType, long size, String path) {

    public Attachment {
        mediaType = mediaType == null || mediaType.isBlank() ? "application/octet-stream" : mediaType.toLowerCase(Locale.ROOT);
    }

    /** 模型可以直接“看”的图片格式。 */
    public boolean viewableImage() {
        return mediaType.equals("image/png") || mediaType.equals("image/jpeg") || mediaType.equals("image/gif")
            || mediaType.equals("image/webp");
    }
}
