package com.pubbge.liharness.server.openai;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 要调用的 OpenAI 兼容服务，前缀 {@code liharness.openai}。
 *
 * @param baseUrl 接口根地址，版本前缀（如 /v1）写在这里
 * @param apiKey  为空时无法调用
 * @param model   发给服务端的模型名
 */
@ConfigurationProperties("liharness.openai")
public record OpenAiProperties(String baseUrl, String apiKey, String model) {
}
