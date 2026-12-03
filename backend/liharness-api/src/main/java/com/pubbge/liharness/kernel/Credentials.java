package com.pubbge.liharness.kernel;

import java.util.Optional;

/**
 * 访问外部服务的密钥，例如模型服务商的 API Key、MCP 服务器的访问令牌。由内核提供。
 *
 * <p>密钥与 settings.yaml 分开保存在仅当前用户可读的文件中：settings.yaml 可能被分享、同步，
 * 也可能被 Agent 的工具读取，而密钥文件对工具不可见。
 *
 * <p>键由插件自行约定，以插件 id 为前缀，例如 {@code openai.deepseek}、{@code mcp.github}。
 */
public interface Credentials {

    Optional<String> find(String key);

    void save(String key, String value);

    void remove(String key);

}
