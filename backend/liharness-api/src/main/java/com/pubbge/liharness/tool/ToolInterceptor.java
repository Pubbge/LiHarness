package com.pubbge.liharness.tool;

import com.pubbge.liharness.kernel.Extension;

/**
 * 工具调用拦截器，用于审批、超时、输出截断等横切逻辑。
 *
 * <p>拦截器可以修改调用后交给下一环，也可以不调用 {@link Chain#proceed} 而直接返回结果，从而拦下这次调用。
 */
public interface ToolInterceptor extends Extension {

    /** 越小越靠外，越先执行。 */
    int order();

    ToolResult intercept(ToolInvocation invocation, Chain chain) throws Exception;

    /** 拦截器链的剩余部分，最末端是工具本身。 */
    @FunctionalInterface
    interface Chain {

        ToolResult proceed(ToolInvocation invocation) throws Exception;
    }
}
