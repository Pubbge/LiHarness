package com.pubbge.liharness.plugins.mcp;

import java.util.List;
import java.util.Map;

/**
 * mcp 插件的配置，对应 settings.yaml 中的 {@code plugins.mcp}。
 *
 * <pre>
 * plugins:
 *   mcp:
 *     servers:
 *       - id: github
 *         command: npx -y @modelcontextprotocol/server-github
 *         env:
 *           GITHUB_PERSONAL_ACCESS_TOKEN: ${credential:mcp.github}
 * </pre>
 */
public record McpSettings(List<Server> servers) {

    public McpSettings {
        servers = servers == null ? List.of() : List.copyOf(servers);
    }

    /**
     * @param id      工具名前缀的一部分：{@code mcp__<id>__<工具名>}
     * @param command 启动命令；args 为空时按空白拆分 command
     * @param env     额外的环境变量，值中可以使用 {@code ${credential:...}} 和 {@code ${env:...}}
     * @param cwd     工作目录，为空时是用户主目录
     */
    public record Server(String id, String command, List<String> args, Map<String, String> env, String cwd) {

        public Server {
            args = args == null ? List.of() : List.copyOf(args);
            env = env == null ? Map.of() : Map.copyOf(env);
        }
    }
}
