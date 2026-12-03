package com.pubbge.liharness.tool;

import com.pubbge.liharness.kernel.Extension;

/** 提供给模型调用的工具。实现必须线程安全，同一实例会被多个回合并发调用。 */
public interface Tool extends Extension {

    /** 告诉模型这个工具做什么、什么时候该用。 */
    String description();

    /** 参数的 JSON Schema。 */
    String parameters();

    /**
     * 执行工具。抛出的异常会被工具管线转成错误结果交给模型，不会中断回合；
     * 取消时应抛出 {@link com.pubbge.liharness.cancel.CancelledException}。
     */
    ToolResult invoke(ToolArguments arguments, ToolContext context) throws Exception;
}
