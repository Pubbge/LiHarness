package com.pubbge.liharness.runtime.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.pubbge.liharness.agent.AgentResult;
import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.llm.ToolCall;
import com.pubbge.liharness.runtime.kernel.ExtensionRegistry;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolFilter;
import com.pubbge.liharness.tool.ToolInterceptor;
import com.pubbge.liharness.tool.ToolInvocation;
import com.pubbge.liharness.tool.ToolResult;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ToolPipelineTest {

    private final ExtensionRegistry registry = new ExtensionRegistry();
    private final ToolPipeline pipeline = new ToolPipeline(registry.extensions(ExtensionPoints.TOOL),
        registry.extensions(ExtensionPoints.TOOL_INTERCEPTOR));
    private final List<String> order = new ArrayList<>();

    @Test
    void runsToolWithParsedArguments() {
        registry.register(ExtensionPoints.TOOL, new Echo());

        ToolResult result = pipeline.invoke(new ToolCall("1", "echo", "{\"text\":\"hi\"}"), ToolFilter.ALL, CONTEXT);

        assertEquals(ToolResult.ok("hi"), result);
    }

    @Test
    void reportsUnknownToolAndListsAvailableOnes() {
        registry.register(ExtensionPoints.TOOL, new Echo());

        ToolResult result = pipeline.invoke(new ToolCall("1", "nope", "{}"), ToolFilter.ALL, CONTEXT);

        assertTrue(result.error());
        assertTrue(result.output().contains("echo"));
    }

    @Test
    void hidesToolsTheFilterDoesNotPermit() {
        registry.register(ExtensionPoints.TOOL, new Echo());

        ToolResult result = pipeline.invoke(new ToolCall("1", "echo", "{\"text\":\"x\"}"),
            ToolFilter.only(Set.of()), CONTEXT);

        assertTrue(result.error());
        assertTrue(pipeline.specs(ToolFilter.only(Set.of())).isEmpty());
    }

    @Test
    void turnsBadJsonAndMissingArgumentsIntoErrors() {
        registry.register(ExtensionPoints.TOOL, new Echo());

        assertTrue(pipeline.invoke(new ToolCall("1", "echo", "{oops"), ToolFilter.ALL, CONTEXT).error());
        ToolResult missing = pipeline.invoke(new ToolCall("1", "echo", "{}"), ToolFilter.ALL, CONTEXT);
        assertTrue(missing.output().contains("缺少参数 text"));
    }

    @Test
    void appliesInterceptorsInOrderAndLetsThemShortCircuit() {
        registry.register(ExtensionPoints.TOOL, new Echo());
        registry.register(ExtensionPoints.TOOL_INTERCEPTOR, new Recorder("outer", 1, false));
        registry.register(ExtensionPoints.TOOL_INTERCEPTOR, new Recorder("inner", 2, true));

        ToolResult result = pipeline.invoke(new ToolCall("1", "echo", "{\"text\":\"x\"}"), ToolFilter.ALL, CONTEXT);

        assertEquals(List.of("outer", "inner"), order);
        assertEquals(ToolResult.error("blocked by inner"), result);
    }

    private final class Recorder implements ToolInterceptor {

        private final String name;
        private final int order;
        private final boolean block;

        Recorder(String name, int order, boolean block) {
            this.name = name;
            this.order = order;
            this.block = block;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public int order() {
            return order;
        }

        @Override
        public ToolResult intercept(ToolInvocation invocation, Chain chain) throws Exception {
            ToolPipelineTest.this.order.add(name);
            return block ? ToolResult.error("blocked by " + name) : chain.proceed(invocation);
        }
    }

    private static final class Echo implements Tool {

        @Override
        public String name() {
            return "echo";
        }

        @Override
        public String description() {
            return "echo";
        }

        @Override
        public String parameters() {
            return "{}";
        }

        @Override
        public ToolResult invoke(ToolArguments arguments, ToolContext context) {
            return ToolResult.ok(arguments.string("text"));
        }
    }

    private static final ToolContext CONTEXT = new ToolContext() {
        @Override
        public Session session() {
            return null;
        }

        @Override
        public String turnId() {
            return "t";
        }

        @Override
        public String callId() {
            return "1";
        }

        @Override
        public Path workspace() {
            return Path.of(".");
        }

        @Override
        public CancellationToken cancel() {
            return CancellationToken.NONE;
        }

        @Override
        public void progress(String message) {
        }

        @Override
        public AgentResult delegate(String agent, String input) {
            throw new UnsupportedOperationException();
        }
    };
}
