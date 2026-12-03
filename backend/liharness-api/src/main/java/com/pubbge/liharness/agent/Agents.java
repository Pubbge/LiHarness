package com.pubbge.liharness.agent;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

/**
 * 用已注册的 Agent 组合出新的 Agent。组合出的 Agent 需要再注册到 {@code ExtensionPoints.AGENT} 才能使用，
 * 它的 {@link Agent#dependsOn()} 会自动填为参与组合的 Agent。
 *
 * <pre>{@code
 * Agent team = Agents.sequence("team", "按规划、执行、评审的顺序完成任务", "planner", "coder", "reviewer");
 * context.register(ExtensionPoints.AGENT, team);
 * }</pre>
 */
public final class Agents {

    private Agents() {
    }

    /** 依次委派，前一个的回答作为后一个的输入，最后一个的回答作为本 Agent 的回答。任一步失败即终止。 */
    public static Agent sequence(String name, String description, String... steps) {
        List<String> agents = List.of(steps);
        requireNotEmpty(agents);
        return new Composite(name, description, Set.copyOf(agents), run -> {
            String input = run.input();
            for (String agent : agents) {
                AgentResult result = run.delegate(agent, input);
                if (!result.succeeded()) {
                    throw new AgentException(agent + " 没有完成：" + result.error(), result);
                }
                input = result.text();
            }
            run.reply(input);
        });
    }

    /** 把同一输入并行交给多个 Agent，回答按传入顺序以分隔线拼接。 */
    public static Agent parallel(String name, String description, String... branches) {
        List<String> agents = List.of(branches);
        requireNotEmpty(agents);
        return new Composite(name, description, Set.copyOf(agents), run -> {
            List<Delegation> delegations = new ArrayList<>(agents.size());
            agents.forEach(agent -> delegations.add(Delegation.of(agent, run.input())));
            List<String> answers = new ArrayList<>(agents.size());
            for (AgentResult result : run.parallel(delegations)) {
                answers.add(result.succeeded() ? result.text() : "（失败：" + result.error() + "）");
            }
            run.reply(String.join("\n\n---\n\n", answers));
        });
    }

    /**
     * 反复委派同一个 Agent，每轮把上一轮的回答作为输入，直到 until 满足或达到 maxRounds。
     * 最后一轮的回答作为本 Agent 的回答。
     */
    public static Agent loop(String name, String description, String agent, int maxRounds,
            Predicate<AgentResult> until) {
        Objects.requireNonNull(until, "until");
        if (maxRounds <= 0) {
            throw new IllegalArgumentException("maxRounds 必须为正数");
        }
        return new Composite(name, description, Set.of(agent), run -> {
            String input = run.input();
            for (int round = 1; round <= maxRounds; round++) {
                AgentResult result = run.delegate(agent, input);
                if (!result.succeeded()) {
                    throw new AgentException(agent + " 没有完成：" + result.error(), result);
                }
                input = result.text();
                if (until.test(result)) {
                    break;
                }
            }
            run.reply(input);
        });
    }

    private static void requireNotEmpty(List<String> agents) {
        if (agents.isEmpty()) {
            throw new IllegalArgumentException("至少需要一个 Agent");
        }
    }

    private record Composite(String name, String description, Set<String> dependsOn, Body body) implements Agent {

        Composite {
            Objects.requireNonNull(name, "name");
            description = description == null ? "" : description;
        }

        @Override
        public void run(AgentRun run) {
            body.run(run);
        }
    }

    @FunctionalInterface
    private interface Body {

        void run(AgentRun run);
    }
}
