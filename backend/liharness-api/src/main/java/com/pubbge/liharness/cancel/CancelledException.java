package com.pubbge.liharness.cancel;

/** 操作因 {@link CancellationToken} 被取消而中止。这是正常的控制流，不是错误，不需要记录堆栈。 */
public final class CancelledException extends RuntimeException {

    public CancelledException() {
        super("已取消", null, false, false);
    }
}
