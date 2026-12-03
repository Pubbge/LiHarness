package com.pubbge.liharness.guard;

import com.pubbge.liharness.kernel.Extension;
import java.util.Optional;

/**
 * 对用户输入和模型最终回答做确定性检查。输入被拦下时回合直接结束、不调用模型；
 * 输出被拦下时回答被替换为拦截说明。
 */
public interface ContentGuard extends Extension {

    /** 拦截原因；放行时为 empty。 */
    default Optional<String> checkInput(String input) {
        return Optional.empty();
    }

    /** 拦截原因；放行时为 empty。 */
    default Optional<String> checkOutput(String answer) {
        return Optional.empty();
    }
}
