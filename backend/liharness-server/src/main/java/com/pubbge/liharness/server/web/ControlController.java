package com.pubbge.liharness.server.web;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.observe.Inspector;
import com.pubbge.liharness.plugins.guardrails.GuardrailsPlugin;
import com.pubbge.liharness.plugins.mcp.McpPlugin;
import com.pubbge.liharness.runtime.Harness;
import com.pubbge.liharness.runtime.kernel.PluginStatus;
import com.pubbge.liharness.tool.ToolApprovals;
import java.lang.System.Logger.Level;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 观测面板与各种开关：面板状态、插件、Agent、工具禁用、人工审批、MCP 服务器。 */
@RestController
class ControlController {

    private static final System.Logger LOG = System.getLogger(ControlController.class.getName());

    /** MCP 服务器配置中引用凭据的占位符，例如 {@code ${credential:mcp.github.GITHUB_TOKEN}} */
    private static final Pattern CREDENTIAL = Pattern.compile("\\$\\{credential:([^}]+)}");

    private final Harness harness;
    private final PluginConfigEditor editor;

    ControlController(Harness harness, PluginConfigEditor editor) {
        this.harness = harness;
        this.editor = editor;
    }

    /**
     * 观测面板的数据：每个 {@link Inspector} 一块，以它的名字为键。单块出错时该块为 null，不影响其他块。
     *
     * @param sessionId 当前查看的会话，可以不传
     */
    @GetMapping("/api/state")
    State state(@RequestParam(required = false) String sessionId) {
        Map<String, Object> panels = new LinkedHashMap<>();
        for (Inspector inspector : harness.extensions(ExtensionPoints.INSPECTOR).all()) {
            try {
                panels.put(inspector.name(), inspector.inspect(sessionId));
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "面板 " + inspector.name() + " 读取失败", e);
                panels.put(inspector.name(), null);
            }
        }
        String running = sessionId == null ? null
            : harness.turns().activeIn(sessionId).map(turn -> turn.turnId()).orElse(null);
        return new State(panels, running);
    }

    @GetMapping("/api/plugins")
    List<PluginStatus> plugins() {
        return harness.plugins().statuses();
    }

    @PutMapping("/api/plugins/{id}")
    PluginStatus setPluginEnabled(@PathVariable String id, @RequestBody Switch request) {
        return request.enabled() ? harness.plugins().enable(id) : harness.plugins().disable(id);
    }

    @GetMapping("/api/agents")
    List<AgentView> agents() {
        return harness.agents().all().stream()
            .map(agent -> new AgentView(agent.name(), agent.description(), harness.turns().missingDependencies(agent)))
            .sorted((a, b) -> a.name().equals("default") ? -1 : b.name().equals("default") ? 1 : a.name().compareTo(b.name()))
            .toList();
    }

    /** 禁用或恢复一个工具。禁用后模型仍能看到它，但调用会被工具守卫拒绝。 */
    @PutMapping("/api/tools/{name}")
    ResponseEntity<Void> setToolEnabled(@PathVariable String name, @RequestBody Switch request) {
        editor.update(GuardrailsPlugin.ID, config -> {
            Set<String> disabled = new LinkedHashSet<>(strings(config.get("disabledTools")));
            if (request.enabled()) {
                disabled.remove(name);
            } else {
                disabled.add(name);
            }
            config.put("disabledTools", new ArrayList<>(disabled));
        });
        return ResponseEntity.noContent().build();
    }

    /** 回传用户在审批卡片上的决定。请求不存在或已结束时返回 404。 */
    @PostMapping("/api/approvals/{requestId}")
    ResponseEntity<Void> decide(@PathVariable String requestId, @RequestBody Decision request) {
        ToolApprovals approvals = harness.service(ToolApprovals.class)
            .orElseThrow(() -> new IllegalStateException("审批功能不可用，请启用 guardrails 插件"));
        return approvals.resolve(requestId, request.approved(), request.trustSession())
            ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
    }

    /**
     * 添加或替换一台 MCP 服务器，随后插件重新连接全部服务器。
     *
     * <p>有 args 时 command 是程序本身，参数逐个传入、不经过 shell，路径里有空格也没关系；没有 args 时按空白拆分 command。
     * 参数开头的 {@code ~} 展开为用户主目录。环境变量的值保存到凭据文件，配置里只写 {@code ${credential:...}} 占位符。
     */
    @PutMapping("/api/mcp/servers/{id}")
    ResponseEntity<Void> saveMcpServer(@PathVariable String id, @RequestBody McpServer request) {
        if (!id.matches("[A-Za-z0-9_-]+")) {
            throw new BadRequestException("服务器 id 只能包含字母、数字、短横线和下划线");
        }
        if (request.command() == null || request.command().isBlank()) {
            throw new BadRequestException("请填写启动命令");
        }
        List<String> args = request.args() == null ? List.of() : request.args().stream().map(ControlController::expandHome).toList();
        Map<String, String> env = new LinkedHashMap<>();
        if (request.env() != null) {
            for (Map.Entry<String, String> variable : request.env().entrySet()) {
                String name = variable.getKey();
                if (name == null || !name.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                    throw new BadRequestException("环境变量名只能包含字母、数字和下划线：" + name);
                }
                if (variable.getValue() == null || variable.getValue().isBlank()) {
                    continue;
                }
                String key = "mcp." + id + "." + name;
                harness.credentials().save(key, variable.getValue().strip());
                env.put(name, "${credential:" + key + "}");
            }
        }
        editor.update(McpPlugin.ID, config -> {
            List<Map<String, Object>> servers = servers(config);
            servers.removeIf(s -> id.equals(s.get("id")));
            Map<String, Object> server = new LinkedHashMap<>();
            server.put("id", id);
            server.put("command", expandHome(request.command().strip()));
            if (!args.isEmpty()) {
                server.put("args", args);
            }
            if (!env.isEmpty()) {
                server.put("env", env);
            }
            servers.add(server);
            config.put("servers", servers);
        });
        return ResponseEntity.noContent().build();
    }

    /** 删除一台 MCP 服务器，连同它保存在凭据文件里的环境变量。 */
    @DeleteMapping("/api/mcp/servers/{id}")
    ResponseEntity<Void> deleteMcpServer(@PathVariable String id) {
        editor.update(McpPlugin.ID, config -> {
            List<Map<String, Object>> servers = servers(config);
            servers.removeIf(s -> {
                if (!id.equals(s.get("id"))) {
                    return false;
                }
                if (s.get("env") instanceof Map<?, ?> env) {
                    for (Object value : env.values()) {
                        Matcher matcher = CREDENTIAL.matcher(String.valueOf(value));
                        if (matcher.matches()) {
                            harness.credentials().remove(matcher.group(1));
                        }
                    }
                }
                return true;
            });
            config.put("servers", servers);
        });
        return ResponseEntity.noContent().build();
    }

    /** 把开头的 {@code ~} 展开为用户主目录：服务器不经过 shell 启动，没有人替它展开。 */
    private static String expandHome(String value) {
        String home = System.getProperty("user.home");
        if (value.equals("~")) {
            return home;
        }
        return value.startsWith("~/") ? home + value.substring(1) : value;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> servers(Map<String, Object> config) {
        List<Map<String, Object>> servers = new ArrayList<>();
        if (config.get("servers") instanceof Collection<?> items) {
            items.stream().filter(Map.class::isInstance).forEach(item -> servers.add(new LinkedHashMap<>((Map<String, Object>) item)));
        }
        return servers;
    }

    private static List<String> strings(Object value) {
        return value instanceof Collection<?> items ? items.stream().map(String::valueOf).toList() : List.of();
    }

    /**
     * @param panels        各个观测面板的数据
     * @param runningTurnId 会话中正在进行的回合，没有时为 null
     */
    record State(Map<String, Object> panels, String runningTurnId) {
    }

    record Switch(boolean enabled) {
    }

    record AgentView(String name, String description, List<String> missingDependencies) {
    }

    record Decision(boolean approved, boolean trustSession) {
    }

    /**
     * @param command 启动命令；args 为空时按空白拆分
     * @param args    参数，可以为空
     * @param env     环境变量，值会保存到凭据文件，可以为空
     */
    record McpServer(String command, List<String> args, Map<String, String> env) {
    }
}
