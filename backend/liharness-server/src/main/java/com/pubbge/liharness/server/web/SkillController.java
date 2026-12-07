package com.pubbge.liharness.server.web;

import com.pubbge.liharness.plugins.skills.SkillLibrary;
import com.pubbge.liharness.runtime.Harness;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** 上传和删除技能。改动立即生效，设置页随后重新读取面板即可看到。 */
@RestController
class SkillController {

    private final Harness harness;

    SkillController(Harness harness) {
        this.harness = harness;
    }

    /**
     * 安装上传的技能：SKILL.md、{@code <名字>.md}，或含 SKILL.md 的 zip 压缩包，可以一次传多个。同名技能会被替换。
     *
     * @return 装好的技能名；文件不合规返回 400 和原因
     */
    @PostMapping("/api/skills")
    Installed upload(@RequestParam("file") List<MultipartFile> files) throws IOException {
        if (files.isEmpty()) {
            throw new BadRequestException("请选择要上传的技能文件");
        }
        SkillLibrary library = library();
        List<String> installed = new ArrayList<>();
        for (MultipartFile file : files) {
            try {
                installed.addAll(library.install(file.getOriginalFilename(), file.getBytes()));
            } catch (IllegalArgumentException e) {
                throw new BadRequestException(file.getOriginalFilename() + "：" + e.getMessage());
            }
        }
        return new Installed(installed);
    }

    /** 删除一个技能，连同它的附带文件。技能不存在时返回 404。 */
    @DeleteMapping("/api/skills/{name}")
    ResponseEntity<Void> delete(@PathVariable String name) throws IOException {
        return library().remove(name) ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
    }

    private SkillLibrary library() {
        return harness.service(SkillLibrary.class)
            .orElseThrow(() -> new IllegalStateException("技能功能不可用，请在“插件”里启用 skills 插件"));
    }

    record Installed(List<String> installed) {
    }
}
