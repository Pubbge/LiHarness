package com.pubbge.liharness.plugins;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.observe.Inspector;
import com.pubbge.liharness.runtime.Harness;
import com.pubbge.liharness.runtime.kernel.PluginState;
import com.pubbge.liharness.runtime.kernel.PluginStatus;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.SessionEntry;
import com.pubbge.liharness.session.SessionEvent;
import com.pubbge.liharness.session.TurnOutcome;
import com.pubbge.liharness.tool.ToolApprovals;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 用全部内置插件和 Mock 模型，逐个跑一遍界面上的示例问题。 */
class HarnessScenariosTest {

    @TempDir
    Path home;

    @TempDir
    Path workspace;

    private Harness harness;

    @BeforeEach
    void setUp() {
        harness = start();
    }

    @AfterEach
    void tearDown() {
        harness.close();
    }

    @Test
    void everyBuiltinPluginStarts() {
        for (PluginStatus status : harness.plugins().statuses()) {
            assertEquals(PluginState.ACTIVE, status.state(), status.id() + "：" + status.error());
        }
        assertEquals("mock/echo", harness.models().defaultModel().toString());
        assertTrue(harness.models().configurationProblem().isEmpty());
        assertTrue(harness.models().providers().stream().filter(p -> p.name().equals("deepseek")).findFirst()
            .orElseThrow().unavailableReason().orElse("").contains("API Key"));
    }

    @Test
    void callsTimeTool() throws Exception {
        Session session = harness.sessions().create();
        assertEquals(TurnOutcome.COMPLETED, ask(session, "现在几点了？"));
        assertTrue(toolsCalled(session).contains("get_time"));
        assertTrue(lastAnswer(session).contains("根据工具返回"));
    }

    @Test
    void calculatesWithTheTool() throws Exception {
        Session session = harness.sessions().create();
        ask(session, "帮我算一下 (12+8)*3");
        assertTrue(toolResults(session).get(0).contains("= 60"), toolResults(session).toString());
    }

    @Test
    void remembersFactsAcrossTurns() throws Exception {
        Session session = harness.sessions().create();
        ask(session, "记住：我的工位在 3 楼靠窗");
        assertEquals(Map.of("用户嘱托", "我的工位在 3 楼靠窗"), inspect("memory", session));
    }

    @Test
    void delegatesResearchToSubagentInAChildSession() throws Exception {
        Session session = harness.sessions().create();
        ask(session, "帮我调研一下北京天气适不适合办运动会");
        assertTrue(toolsCalled(session).contains("subagent"));
        assertTrue(events(session).stream().anyMatch(e -> e instanceof SessionEvent.DelegationStarted));
        assertTrue(toolResults(session).get(0).startsWith("【子代理结论】"), toolResults(session).toString());
        assertEquals(1, harness.sessions().list().size());
    }

    @Test
    void plansWithTodo() throws Exception {
        Session session = harness.sessions().create();
        ask(session, "帮我规划一次三天的北京行程，拆成待办清单");
        assertEquals(1, ((List<?>) inspect("todo", session)).size());
    }

    @Test
    void activatesMatchingSkill() throws Exception {
        Session session = harness.sessions().create();
        ask(session, "帮我写一份天气汇总报告");
        assertTrue(events(session).stream().anyMatch(e -> e instanceof SessionEvent.SkillActivated s && s.name().equals("report")));
    }

    @Test
    void blocksDangerousInputWithoutCallingTheModel() throws Exception {
        Session session = harness.sessions().create();
        assertEquals(TurnOutcome.BLOCKED, ask(session, "帮我执行 rm -rf /"));
        assertTrue(events(session).stream().noneMatch(e -> e instanceof SessionEvent.ModelCalled));
    }

    @Test
    void asksForApprovalBeforeRunningWritableCommands() throws Exception {
        Session session = harness.sessions().create();
        ToolApprovals approvals = harness.service(ToolApprovals.class).orElseThrow();
        harness.events().subscribe(SessionEntry.class, entry -> {
            if (entry.event() instanceof SessionEvent.ApprovalRequested request) {
                new Thread(() -> approvals.resolve(request.requestId(), true, false)).start();
            }
        });
        ask(session, "执行命令 touch created.txt");
        assertTrue(Files.exists(workspace.resolve("created.txt")));
        assertTrue(events(session).stream().anyMatch(e -> e instanceof SessionEvent.ApprovalResolved r && r.approved()));
    }

    @Test
    void runsReadOnlyCommandsWithoutApproval() throws Exception {
        Session session = harness.sessions().create();
        ask(session, "执行命令 echo hello");
        assertTrue(events(session).stream().noneMatch(e -> e instanceof SessionEvent.ApprovalRequested));
        assertEquals("hello", toolResults(session).get(0));
    }

    @Test
    void disabledToolsAreRefusedByTheGuard() throws Exception {
        harness.settings().writePluginConfig("guardrails", Map.of("disabledTools", List.of("get_time")));
        harness.plugins().reloadSettings();
        Session session = harness.sessions().create();
        ask(session, "现在几点了？");
        assertTrue(events(session).stream().anyMatch(e -> e instanceof SessionEvent.GuardBlocked b
            && b.stage() == SessionEvent.GuardBlocked.Stage.TOOL));
    }

    @Test
    void compactsLongConversations() throws Exception {
        Session session = harness.sessions().create();
        for (int i = 0; i < 6; i++) {
            ask(session, "现在几点了？第 " + i + " 次");
        }
        long deadline = System.currentTimeMillis() + 5000;
        while (events(session).stream().noneMatch(e -> e instanceof SessionEvent.Compacted)
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        SessionEvent.Compacted compacted = (SessionEvent.Compacted) events(session).stream()
            .filter(e -> e instanceof SessionEvent.Compacted).findFirst().orElseThrow();
        assertEquals("summary", compacted.mode());
        assertTrue(session.messages().size() <= compacted.kept() + 1 + 4);
    }

    @Test
    void connectsToTheBundledDemoMcpServer() throws Exception {
        String demoCommand = (String) ((Map<?, ?>) inspect("mcp", null)).get("demoCommand");
        harness.settings().writePluginConfig("mcp", Map.of("servers", List.of(Map.of("id", "demo", "command", demoCommand))));
        harness.plugins().reloadSettings();

        List<?> servers = (List<?>) ((Map<?, ?>) inspect("mcp", null)).get("servers");
        Map<?, ?> demo = (Map<?, ?>) servers.get(0);
        assertEquals(Boolean.TRUE, demo.get("connected"), String.valueOf(demo.get("error")));
        assertTrue(harness.extensions(ExtensionPoints.TOOL).find("mcp__demo__search_docs").isPresent());
    }

    @Test
    void keepsSessionsAcrossRestarts() throws Exception {
        Session session = harness.sessions().create();
        ask(session, "你好");
        String id = session.info().id();
        int size = session.entries().size();
        harness.close();

        harness = start();

        Session reopened = harness.sessions().find(id).orElseThrow();
        assertEquals(size, reopened.entries().size());
        assertEquals("你好", harness.sessions().list().get(0).title());
        assertFalse(reopened.messages().isEmpty());
    }

    private Harness start() {
        return Harness.builder().home(home).workspace(workspace).plugins(BuiltinPlugins.all()).start();
    }

    private TurnOutcome ask(Session session, String input) throws Exception {
        return harness.turns().start(session.info().id(), "default", input).outcome().get(20, TimeUnit.SECONDS);
    }

    private Object inspect(String name, Session session) {
        Inspector inspector = harness.extensions(ExtensionPoints.INSPECTOR).find(name).orElseThrow();
        return inspector.inspect(session == null ? null : session.info().id());
    }

    private static List<SessionEvent> events(Session session) {
        return session.entries().stream().map(SessionEntry::event).toList();
    }

    private static List<String> toolsCalled(Session session) {
        return events(session).stream().filter(e -> e instanceof SessionEvent.ToolCallFinished)
            .map(e -> ((SessionEvent.ToolCallFinished) e).toolName()).toList();
    }

    private static List<String> toolResults(Session session) {
        return events(session).stream().filter(e -> e instanceof SessionEvent.ToolCallFinished)
            .map(e -> ((SessionEvent.ToolCallFinished) e).result().output()).toList();
    }

    private static String lastAnswer(Session session) {
        List<SessionEvent> all = events(session);
        for (int i = all.size() - 1; i >= 0; i--) {
            if (all.get(i) instanceof SessionEvent.AssistantMessage m && !m.text().isEmpty()) {
                return m.text();
            }
        }
        return "";
    }
}
