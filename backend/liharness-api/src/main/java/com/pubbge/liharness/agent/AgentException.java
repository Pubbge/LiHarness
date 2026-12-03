package com.pubbge.liharness.agent;

/** 委派没有得到可用的结果。 */
public final class AgentException extends RuntimeException {

    private final AgentResult result;

    public AgentException(String message, AgentResult result) {
        super(message);
        this.result = result;
    }

    public AgentResult result() {
        return result;
    }
}
