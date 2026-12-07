package com.pubbge.liharness.runtime.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.pubbge.liharness.agent.Agent;
import com.pubbge.liharness.agent.AgentResult;
import com.pubbge.liharness.agent.AgentRun;
import com.pubbge.liharness.agent.Agents;
import com.pubbge.liharness.guard.ContentGuard;
import com.pubbge.liharness.kernel.ConfigurationException;
import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.runtime.kernel.EventBus;
import com.pubbge.liharness.runtime.kernel.ExtensionRegistry;
import com.pubbge.liharness.runtime.kernel.ServiceRegistry;
import com.pubbge.liharness.runtime.session.EventSourcedSessions;
import com.pubbge.liharness.runtime.session.ListSessionStore;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.SessionEntry;
import com.pubbge.liharness.session.SessionEvent;
import com.pubbge.liharness.session.SessionStore;
import com.pubbge.liharness.session.TurnOutcome;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TurnRunnerTest {

    private final ExtensionRegistry extensions = new ExtensionRegistry();
    private EventSourcedSessions sessions;
    private TurnRunner runner;

    @BeforeEach
    void setUp() {
        EventBus events = new EventBus();
        ServiceRegistry services = new ServiceRegistry(events);
        services.provide(SessionStore.class, new ListSessionStore());
        sessions = new EventSourcedSessions(services, events, Clock.systemUTC());
        runner = new TurnRunner(sessions, extensions.extensions(ExtensionPoints.AGENT),
            extensions.extensions(ExtensionPoints.CONTENT_GUARD), Executors.newCachedThreadPool(), Path.of("."));
    }

    @AfterEach
    void tearDown() {
        runner.close();
    }

    @Test
    void recordsTheWholeTurnInTheSession() throws Exception {
        extensions.register(ExtensionPoints.AGENT, agent("echo", run -> run.reply("收到：" + run.input())));
        Session session = sessions.create();

        TurnOutcome outcome = runner.start(session.info().id(), "echo", "你好").outcome().get(5, TimeUnit.SECONDS);

        assertEquals(TurnOutcome.COMPLETED, outcome);
        List<SessionEvent> events = events(session);
        assertTrue(events.get(0) instanceof SessionEvent.TurnStarted);
        assertEquals(new SessionEvent.UserMessage("你好", List.of()), events.get(1));
        assertEquals("收到：你好", ((SessionEvent.AssistantMessage) events.get(2)).text());
        assertTrue(events.get(3) instanceof SessionEvent.TurnFinished);
    }

    @Test
    void blocksInputBeforeRunningTheAgent() throws Exception {
        extensions.register(ExtensionPoints.AGENT, agent("echo", run -> run.reply("不该运行")));
        extensions.register(ExtensionPoints.CONTENT_GUARD, new ContentGuard() {
            @Override
            public String name() {
                return "words";
            }

            @Override
            public Optional<String> checkInput(String input) {
                return input.contains("rm -rf") ? Optional.of("危险") : Optional.empty();
            }
        });
        Session session = sessions.create();

        TurnOutcome outcome = runner.start(session.info().id(), "echo", "rm -rf /").outcome().get(5, TimeUnit.SECONDS);

        assertEquals(TurnOutcome.BLOCKED, outcome);
        assertTrue(events(session).stream().noneMatch(e -> e instanceof SessionEvent.AssistantMessage));
        assertTrue(events(session).stream().anyMatch(e -> e instanceof SessionEvent.GuardBlocked));
    }

    @Test
    void rejectsASecondTurnInTheSameSessionAndSupportsCancel() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        extensions.register(ExtensionPoints.AGENT, agent("slow", run -> {
            started.countDown();
            while (true) {
                run.cancel().throwIfCancelled();
                Thread.onSpinWait();
            }
        }));
        Session session = sessions.create();
        var turn = runner.start(session.info().id(), "slow", "1");
        started.await(5, TimeUnit.SECONDS);

        assertThrows(IllegalStateException.class, () -> runner.start(session.info().id(), "slow", "2"));
        assertTrue(runner.cancel(turn.turnId()));
        assertEquals(TurnOutcome.CANCELLED, turn.outcome().get(5, TimeUnit.SECONDS));
    }

    @Test
    void refusesToStartWhenADependencyIsMissing() {
        extensions.register(ExtensionPoints.AGENT, Agents.sequence("team", "", "planner", "coder"));
        Session session = sessions.create();

        ConfigurationException e = assertThrows(ConfigurationException.class,
            () -> runner.start(session.info().id(), "team", "做点事"));
        assertTrue(e.getMessage().contains("coder"));
    }

    @Test
    void delegatesIntoChildSessions() throws Exception {
        extensions.register(ExtensionPoints.AGENT, agent("upper", run -> run.reply(run.input().toUpperCase())));
        extensions.register(ExtensionPoints.AGENT, agent("lead", run -> {
            AgentResult result = run.delegate("upper", "abc");
            run.reply("子任务结果：" + result.text());
        }));
        Session session = sessions.create();

        runner.start(session.info().id(), "lead", "开始").outcome().get(5, TimeUnit.SECONDS);

        SessionEvent.DelegationStarted started = events(session).stream()
            .filter(e -> e instanceof SessionEvent.DelegationStarted).map(e -> (SessionEvent.DelegationStarted) e)
            .findFirst().orElseThrow();
        Session child = sessions.find(started.childSessionId()).orElseThrow();
        String answer = events(session).stream().filter(e -> e instanceof SessionEvent.AssistantMessage)
            .map(e -> ((SessionEvent.AssistantMessage) e).text()).findFirst().orElseThrow();
        assertEquals("子任务结果：ABC", answer);
        assertEquals(session.info().id(), child.info().parentId());
        assertEquals(1, sessions.list().size());
    }

    private static List<SessionEvent> events(Session session) {
        return session.entries().stream().map(SessionEntry::event).toList();
    }

    private static Agent agent(String name, java.util.function.Consumer<AgentRun> body) {
        return new Agent() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public String description() {
                return "";
            }

            @Override
            public void run(AgentRun run) {
                body.accept(run);
            }
        };
    }
}
