package com.pubbge.liharness.plugins.prompt;

import com.pubbge.liharness.prompt.PromptContext;
import com.pubbge.liharness.prompt.PromptSection;
import java.util.Optional;

/** 助手的身份和行为规则。只写行为边界，不罗列工具：工具清单随请求单独发给模型。 */
final class IdentitySection implements PromptSection {

    private static final String RULES = """
        你是 LiHarness，一个运行在用户电脑上的 AI 助手。
        规则：
        1. 闲聊直接回答；需要实时数据、计算、时间、文件、命令、持久记忆或任务清单时，调用对应的工具，不要编造结果。
        2. 多步任务先用 todo 工具拆解计划，边做边勾掉。
        3. 用户说出值得记住的稳定事实时，用 memory 工具保存。
        4. 工具的结果只用来支撑回答，不要向用户复述原始输出。
        5. 回答使用用户的语言，简洁明了。""";

    @Override
    public String name() {
        return "identity";
    }

    @Override
    public int order() {
        return 0;
    }

    @Override
    public Optional<String> render(PromptContext context) {
        return Optional.of(RULES);
    }
}
