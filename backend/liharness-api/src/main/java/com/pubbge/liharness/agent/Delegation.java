package com.pubbge.liharness.agent;

import java.util.Objects;

/** 一项委派：把 input 交给名为 agent 的 Agent。 */
public record Delegation(String agent, String input) {

    public Delegation {
        Objects.requireNonNull(agent, "agent");
        Objects.requireNonNull(input, "input");
    }

    public static Delegation of(String agent, String input) {
        return new Delegation(agent, input);
    }
}
