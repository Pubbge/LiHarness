package com.pubbge.liharness.prompt;

import com.pubbge.liharness.kernel.Extension;
import java.util.Optional;

/** 系统提示词的一个段落。每次调用模型前都会重新渲染，所以可以包含时间、工作区状态等动态内容。 */
public interface PromptSection extends Extension {

    /** 越小越靠前。 */
    int order();

    /** 本段内容；与当前上下文无关时返回 empty。 */
    Optional<String> render(PromptContext context);
}
