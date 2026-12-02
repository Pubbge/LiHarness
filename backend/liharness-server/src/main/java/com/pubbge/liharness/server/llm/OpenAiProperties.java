package com.pubbge.liharness.server.llm;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 预置的 GLM 服务商的地址和模型，前缀 {@code liharness.openai}。API Key 从环境变量 GLM_API_KEY 读取。
 *
 * @param baseUrl 接口根地址，版本前缀（如 /v1）写在这里
 * @param models  可用的模型名
 */
@ConfigurationProperties("liharness.openai")
public record OpenAiProperties(String baseUrl, List<String> models) {
}
