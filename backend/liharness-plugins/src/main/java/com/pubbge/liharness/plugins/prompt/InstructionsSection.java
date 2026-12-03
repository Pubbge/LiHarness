package com.pubbge.liharness.plugins.prompt;

import com.pubbge.liharness.prompt.PromptContext;
import com.pubbge.liharness.prompt.PromptSection;
import java.util.Optional;

/** 当前 Agent 角色文件中的说明。没有说明时不输出。 */
final class InstructionsSection implements PromptSection {

    @Override
    public String name() {
        return "instructions";
    }

    @Override
    public int order() {
        return 200;
    }

    @Override
    public Optional<String> render(PromptContext context) {
        return context.instructions().isBlank() ? Optional.empty() : Optional.of(context.instructions());
    }
}
