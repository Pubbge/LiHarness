package com.pubbge.liharness.server.web;

import com.pubbge.liharness.llm.Attachment;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** 上传聊天附件。上传后得到 id，发消息时在 attachments 里引用。 */
@RestController
class AttachmentController {

    /** 一次最多上传的文件数 */
    static final int MAX_FILES = 20;

    private final AttachmentStore store;

    AttachmentController(AttachmentStore store) {
        this.store = store;
    }

    @PostMapping("/api/attachments")
    List<AttachmentView> upload(@RequestParam("file") List<MultipartFile> files) throws IOException {
        if (files.isEmpty()) {
            throw new BadRequestException("请选择文件");
        }
        if (files.size() > MAX_FILES) {
            throw new BadRequestException("一次最多上传 " + MAX_FILES + " 个文件");
        }
        List<AttachmentView> saved = new ArrayList<>();
        for (MultipartFile file : files) {
            try (InputStream in = file.getInputStream()) {
                saved.add(AttachmentView.of(store.save(file.getOriginalFilename(), file.getContentType(), file.getSize(), in)));
            }
        }
        return saved;
    }

    /** 删除还没发出去的附件，例如用户在输入框里点了移除。附件不存在时返回 404。 */
    @DeleteMapping("/api/attachments/{id}")
    ResponseEntity<Void> delete(@PathVariable String id) throws IOException {
        return store.delete(id) ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
    }

    /** 返回给前端的附件信息，不含本机路径。 */
    record AttachmentView(String id, String name, String mediaType, long size) {

        static AttachmentView of(Attachment attachment) {
            return new AttachmentView(attachment.id(), attachment.name(), attachment.mediaType(), attachment.size());
        }
    }
}
