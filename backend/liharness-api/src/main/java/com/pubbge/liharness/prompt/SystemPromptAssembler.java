package com.pubbge.liharness.prompt;

/** 按顺序渲染全部 {@link PromptSection} 并拼接成系统提示词。由内核提供。 */
public interface SystemPromptAssembler {

    String assemble(PromptContext context);
}
