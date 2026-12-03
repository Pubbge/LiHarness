package com.pubbge.liharness.kernel;

/** 配置缺失或错误。消息面向用户，应当说明哪里错了、怎么改。 */
public final class ConfigurationException extends RuntimeException {

    public ConfigurationException(String message) {
        super(message);
    }

    public ConfigurationException(String message, Throwable cause) {
        super(message, cause);
    }

}
