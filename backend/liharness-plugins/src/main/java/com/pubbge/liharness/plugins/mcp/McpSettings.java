package com.pubbge.liharness.plugins.mcp;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * mcp 插件的配置，对应 settings.yaml 中的 {@code plugins.mcp}。
 *
 * <pre>
 * plugins:
 *   mcp:
 *     servers:
 *       - id: github                       # 本机进程（stdio）
 *         command: npx -y @modelcontextprotocol/server-github
 *         env:
 *           GITHUB_PERSONAL_ACCESS_TOKEN: ${credential:mcp.github.GITHUB_PERSONAL_ACCESS_TOKEN}
 *       - id: docs                         # 远程服务器（Streamable HTTP）
 *         type: http
 *         url: https://example.com/mcp
 *         headers:
 *           Authorization: ${credential:mcp.docs.header.Authorization}
 *       - id: legacy                       # 远程服务器（旧版 HTTP + SSE）
 *         type: sse
 *         url: http://127.0.0.1:8000/sse
 * </pre>
 */
public record McpSettings(List<Server> servers) {

    public McpSettings {
        servers = servers == null ? List.of() : List.copyOf(servers);
    }

    /** 传输方式。 */
    public enum Transport {
        /** 后端启动本机进程，通过标准输入输出通信 */
        STDIO,
        /** Streamable HTTP：当前规范推荐的远程传输 */
        HTTP,
        /** 旧版 HTTP + SSE */
        SSE;

        /** 解析配置里的 type；没写时有 url 就是 http，否则是 stdio。 */
        static Transport of(String type, String url) {
            if (type == null || type.isBlank()) {
                return url == null || url.isBlank() ? STDIO : HTTP;
            }
            return switch (type.strip().toLowerCase(Locale.ROOT)) {
                case "stdio" -> STDIO;
                case "http", "streamable-http", "streamable_http", "streamablehttp" -> HTTP;
                case "sse" -> SSE;
                default -> throw new IllegalArgumentException("不认识的 MCP 传输方式：" + type + "（可选 stdio、http、sse）");
            };
        }

        public String id() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * @param id      工具名前缀的一部分：{@code mcp__<id>__<工具名>}
     * @param type    传输方式：stdio、http、sse；为空时按有没有 url 推断
     * @param command stdio：启动命令；args 为空时按空白拆分 command
     * @param env     stdio：额外的环境变量，值中可以使用 {@code ${credential:...}} 和 {@code ${env:...}}
     * @param cwd     stdio：工作目录，为空时是用户主目录
     * @param url     http / sse：服务器地址
     * @param headers http / sse：每个请求都带上的请求头（例如 Authorization），值同样可以引用凭据
     */
    public record Server(String id, String type, String command, List<String> args, Map<String, String> env, String cwd,
            String url, Map<String, String> headers) {

        public Server {
            args = args == null ? List.of() : List.copyOf(args);
            env = env == null ? Map.of() : Map.copyOf(env);
            headers = headers == null ? Map.of() : Map.copyOf(headers);
        }

        public Transport transport() {
            return Transport.of(type, url);
        }
    }
}
