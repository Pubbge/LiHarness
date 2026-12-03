package com.pubbge.liharness.runtime.prompt;

import com.pubbge.liharness.kernel.Extensions;
import com.pubbge.liharness.prompt.PromptContext;
import com.pubbge.liharness.prompt.PromptSection;
import com.pubbge.liharness.prompt.SystemPromptAssembler;
import java.lang.System.Logger.Level;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** 按 {@link PromptSection#order()} 渲染并以空行拼接。单个段落渲染失败时跳过该段并记录日志。 */
public final class OrderedSystemPromptAssembler implements SystemPromptAssembler {

    private static final System.Logger LOG = System.getLogger(OrderedSystemPromptAssembler.class.getName());

    private final Extensions<PromptSection> sections;

    public OrderedSystemPromptAssembler(Extensions<PromptSection> sections) {
        this.sections = sections;
    }

    @Override
    public String assemble(PromptContext context) {
        List<String> parts = new ArrayList<>();
        for (PromptSection section : sections.all().stream().sorted(Comparator.comparingInt(PromptSection::order)).toList()) {
            try {
                Optional<String> text = section.render(context);
                text.filter(t -> !t.isBlank()).ifPresent(t -> parts.add(t.strip()));
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "提示词段落 " + section.name() + " 渲染失败，已跳过", e);
            }
        }
        return String.join("\n\n", parts);
    }
}
