package com.pubbge.liharness.tool;

import com.pubbge.liharness.llm.ToolCall;
import com.pubbge.liharness.llm.ToolSpec;
import java.util.List;

/** 工具的调用入口：查找工具、解析参数、经过拦截器链执行。由内核提供。 */
public interface ToolInvoker {

    /** filter 允许的全部工具，按名字排序，保证发给模型的顺序稳定。 */
    List<ToolSpec> specs(ToolFilter filter);

    /**
     * 执行一次调用。不抛出业务异常：工具不存在、不被允许、参数错误、执行失败都以错误结果返回。
     *
     * @throws com.pubbge.liharness.cancel.CancelledException 调用被取消
     */
    ToolResult invoke(ToolCall call, ToolFilter filter, ToolContext context);
}
