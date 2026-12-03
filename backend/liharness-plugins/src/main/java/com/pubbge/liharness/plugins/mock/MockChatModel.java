package com.pubbge.liharness.plugins.mock;

import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.llm.ChatChunk;
import com.pubbge.liharness.llm.ChatModel;
import com.pubbge.liharness.llm.ChatRequest;
import com.pubbge.liharness.llm.ChatStream;
import com.pubbge.liharness.llm.FinishReason;
import com.pubbge.liharness.llm.Message;
import com.pubbge.liharness.llm.Role;
import com.pubbge.liharness.llm.TokenUsage;
import com.pubbge.liharness.llm.Tokens;
import com.pubbge.liharness.llm.ToolSpec;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 不联网的演示模型：按输入中的关键词返回符合协议的工具调用，拿到工具结果后把它们组织成回答。
 * 协议是真的，智能是演的，用来在没有 API Key 时完整观察 Agent 的执行过程。
 *
 * <p>只看本轮用户输入之后的消息：还没有工具结果时按关键词决定调用哪个工具，有了结果就给出最终回答。
 */
final class MockChatModel implements ChatModel {

    private static final Pattern EXPRESSION = Pattern.compile("[-+*/().\\d\\s]*\\d\\s*[-+*/]\\s*[-+*/().\\d\\s]*\\d\\)?");
    private static final Pattern CITY = Pattern.compile("北京|上海|广州|深圳|杭州|成都|西安|新加坡");
    private static final long CHUNK_DELAY_MILLIS = 15;

    @Override
    public ChatStream stream(ChatRequest request, CancellationToken cancel) {
        List<Message> turn = currentTurn(request.messages());
        String input = turn.isEmpty() ? "" : turn.get(0).text();
        List<String> observations = turn.stream().filter(m -> m.role() == Role.TOOL).map(Message::text).toList();
        Set<String> tools = request.tools().stream().map(ToolSpec::name).collect(Collectors.toSet());

        List<ChatChunk> chunks = new ArrayList<>();
        Call call = observations.isEmpty() ? chooseTool(input, tools) : null;
        long promptTokens = request.messages().stream().mapToLong(m -> Tokens.estimate(m.text())).sum()
            + Tokens.estimate(request.systemPrompt());
        if (call != null) {
            chunks.add(new ChatChunk.ToolCallDelta(0, "call_" + call.tool + "_" + turn.size(), call.tool, call.arguments));
            chunks.add(new ChatChunk.Finished(FinishReason.TOOL_USE, new TokenUsage(promptTokens, 20)));
        } else {
            String answer = observations.isEmpty() ? chat(input)
                : "（Mock 模型）根据工具返回：" + String.join("；", observations) + "。以上来自真实的工具执行链路，右侧时序图可以看到完整过程。";
            for (int i = 0; i < answer.length(); i += 3) {
                chunks.add(new ChatChunk.TextDelta(answer.substring(i, Math.min(answer.length(), i + 3))));
            }
            chunks.add(new ChatChunk.Finished(FinishReason.END_TURN, new TokenUsage(promptTokens, Tokens.estimate(answer))));
        }
        return new ScriptedStream(chunks, cancel, CHUNK_DELAY_MILLIS);
    }

    private static Call chooseTool(String input, Set<String> tools) {
        Matcher expression = EXPRESSION.matcher(input);
        if (tools.contains("calculator") && expression.find()) {
            return new Call("calculator", json("expression", expression.group().strip()));
        }
        if (tools.contains("subagent") && containsAny(input, "调研", "研究", "子代理")) {
            return new Call("subagent", json("task", input + "（请基于工具事实给出精炼结论）"));
        }
        if (tools.contains("get_weather") && input.contains("天气")) {
            Matcher city = CITY.matcher(input);
            return new Call("get_weather", json("city", city.find() ? city.group() : "北京"));
        }
        if (tools.contains("get_time") && containsAny(input, "几点", "时间", "日期")) {
            return new Call("get_time", "{}");
        }
        if (tools.contains("memory") && containsAny(input, "记住", "记一下")) {
            String fact = input.replaceFirst(".*?(记住|记一下)[:：]?", "").replaceFirst("[。！!？?\\s]+$", "").strip();
            return new Call("memory", "{\"command\":\"write\",\"key\":\"用户嘱托\",\"value\":" + quote(fact.isEmpty() ? input : fact) + "}");
        }
        if (tools.contains("memory") && containsAny(input, "刚才", "嘱托", "还记得")) {
            return new Call("memory", "{\"command\":\"keys\"}");
        }
        if (tools.contains("todo") && containsAny(input, "待办", "todo", "计划")) {
            if (containsAny(input, "列", "哪些", "查看")) {
                return new Call("todo", "{\"action\":\"list\"}");
            }
            return new Call("todo", "{\"action\":\"add\",\"item\":" + quote(abbreviate(input, 30)) + "}");
        }
        if (tools.contains("run_command") && containsAny(input, "执行命令", "运行命令")) {
            String command = input.replaceFirst(".*?(执行命令|运行命令)[:：]?\\s*", "").replaceFirst("[。！!？?\\s]+$", "").strip();
            return new Call("run_command", json("command", command.isEmpty() ? "uname -a" : command));
        }
        return null;
    }

    private static String chat(String input) {
        if (input.isBlank()) {
            return "（Mock 模型）请输入内容。";
        }
        if (input.contains("你是谁")) {
            return "（Mock 模型）我是不联网的演示模型：协议是真的（OpenAI tools 格式），智能是演的。在设置里添加模型服务商后即可换成真实模型。";
        }
        return "（Mock 模型）已收到：" + abbreviate(input, 60) + "。当前是演示模式，天气、计算、时间、记忆、待办、调研、执行命令类的问题会触发真实的工具链路（现在是 "
            + LocalTime.now().truncatedTo(ChronoUnit.MINUTES) + "）。";
    }

    /** 最后一条用户消息及其之后的消息。 */
    private static List<Message> currentTurn(List<Message> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i).role() == Role.USER) {
                return messages.subList(i, messages.size());
            }
        }
        return List.of();
    }

    private static boolean containsAny(String text, String... words) {
        for (String word : words) {
            if (text.contains(word)) {
                return true;
            }
        }
        return false;
    }

    private static String abbreviate(String text, int length) {
        String line = text.strip();
        return line.length() > length ? line.substring(0, length) + "…" : line;
    }

    private static String json(String key, String value) {
        return "{" + quote(key) + ":" + quote(value) + "}";
    }

    private static String quote(String text) {
        StringBuilder out = new StringBuilder("\"");
        for (char c : text.toCharArray()) {
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> out.append(c);
            }
        }
        return out.append('"').toString();
    }

    private record Call(String tool, String arguments) {
    }
}
