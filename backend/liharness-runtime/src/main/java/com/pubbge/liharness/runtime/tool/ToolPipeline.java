package com.pubbge.liharness.runtime.tool;

import com.pubbge.liharness.cancel.CancelledException;
import com.pubbge.liharness.kernel.Extensions;
import com.pubbge.liharness.llm.ToolCall;
import com.pubbge.liharness.llm.ToolSpec;
import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolFilter;
import com.pubbge.liharness.tool.ToolInterceptor;
import com.pubbge.liharness.tool.ToolInvocation;
import com.pubbge.liharness.tool.ToolInvoker;
import com.pubbge.liharness.tool.ToolResult;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * 内核提供的 {@link ToolInvoker}：查找工具 → 解析参数 → 依次经过拦截器 → 执行工具 → 把异常转成错误结果。
 *
 * <p>每次调用都读取扩展点的实时视图，插件新增或撤销工具后立即生效。错误结果的文字面向模型，
 * 要说清楚错在哪、怎么改，模型据此自行纠正。
 */
public final class ToolPipeline implements ToolInvoker {

    private final Extensions<Tool> tools;
    private final Extensions<ToolInterceptor> interceptors;

    public ToolPipeline(Extensions<Tool> tools, Extensions<ToolInterceptor> interceptors) {
        this.tools = tools;
        this.interceptors = interceptors;
    }

    @Override
    public List<ToolSpec> specs(ToolFilter filter) {
        return tools.all().stream()
            .filter(tool -> filter.permits(tool.name()))
            .sorted(Comparator.comparing(Tool::name))
            .map(tool -> new ToolSpec(tool.name(), tool.description(), tool.parameters()))
            .toList();
    }

    @Override
    public ToolResult invoke(ToolCall call, ToolFilter filter, ToolContext context) {
        Optional<Tool> tool = tools.find(call.name());
        if (tool.isEmpty() || !filter.permits(call.name())) {
            String available = String.join(", ", specs(filter).stream().map(ToolSpec::name).toList());
            return ToolResult.error("没有名为 " + call.name() + " 的工具。可用的工具：" + available);
        }
        ToolArguments arguments;
        try {
            arguments = new JsonToolArguments(call.arguments());
        } catch (IllegalArgumentException e) {
            return ToolResult.error(e.getMessage());
        }
        List<ToolInterceptor> chain = interceptors.all().stream()
            .sorted(Comparator.comparingInt(ToolInterceptor::order))
            .toList();
        try {
            ToolResult result = proceed(chain, 0, new ToolInvocation(tool.get(), call, arguments, context));
            return result == null ? ToolResult.error("工具没有返回结果") : result;
        } catch (CancelledException e) {
            throw e;
        } catch (IllegalArgumentException e) {
            return ToolResult.error("参数错误：" + e.getMessage());
        } catch (Exception e) {
            return ToolResult.error("工具执行失败：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }
    }

    private static ToolResult proceed(List<ToolInterceptor> chain, int index, ToolInvocation invocation)
            throws Exception {
        if (index == chain.size()) {
            return invocation.tool().invoke(invocation.arguments(), invocation.context());
        }
        return chain.get(index).intercept(invocation, next -> proceed(chain, index + 1, next));
    }
}
