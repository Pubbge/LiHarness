package com.pubbge.liharness.plugins.compaction;

import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.llm.ChatRequest;
import com.pubbge.liharness.llm.Message;
import com.pubbge.liharness.llm.ModelCatalog;
import com.pubbge.liharness.llm.ResolvedModel;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.SessionEntry;
import com.pubbge.liharness.session.SessionEvent;
import java.lang.System.Logger.Level;
import java.util.List;
import java.util.OptionalLong;
import java.util.stream.Collectors;

/**
 * 会话的模型消息超过阈值时，把较早的部分交给模型写成摘要，记一条 {@link SessionEvent.Compacted}；
 * 投影时被压缩的部分由摘要代替。摘要失败时退化为直接丢弃较早的部分（滑动窗口）。
 *
 * <p>保留部分总是从某条用户消息开始，不会把一次工具调用和它的结果拆开。
 */
final class Compactor {

    static final String PROMPT = """
        压缩下面这段 Agent 会话。保留：目标、做出的决定、稳定的事实、已完成的步骤、当前状态和下一步。
        丢弃寒暄和可以重新获取的细节。不确定的信息标为"未验证"。直接输出简洁的摘要。""";
    private static final System.Logger LOG = System.getLogger(Compactor.class.getName());
    private static final int SUMMARY_TOKENS = 1024;
    private static final int SNIPPET = 300;

    private final ModelCatalog models;
    private final CompactionSettings settings;

    Compactor(ModelCatalog models, CompactionSettings settings) {
        this.models = models;
        this.settings = settings;
    }

    /** 需要时压缩。返回是否写入了压缩记录。 */
    boolean compactIfNeeded(Session session) {
        int before = session.messages().size();
        if (before <= settings.threshold()) {
            return false;
        }
        List<SessionEntry> entries = session.entries();
        int start = startOfLiveHistory(entries);
        OptionalLong boundary = boundary(entries, start);
        if (boundary.isEmpty()) {
            return false;
        }
        long keepFrom = boundary.getAsLong();
        String transcript = transcript(entries, start, keepFrom);
        int kept = countMessages(entries, keepFrom);
        String summary;
        String mode;
        try {
            summary = summarize(transcript);
            mode = "summary";
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "会话 " + session.info().id() + " 的摘要生成失败，改用滑动窗口：" + e.getMessage());
            summary = "（较早的对话已丢弃）";
            mode = "sliding";
        }
        session.append(new SessionEvent.Compacted(summary, keepFrom, mode, before, Math.max(0, before - kept), kept), null);
        return true;
    }

    /** 最后一次清空对话或上一次压缩保留部分的起点之后，才是需要考虑的历史。 */
    private static int startOfLiveHistory(List<SessionEntry> entries) {
        for (int i = entries.size() - 1; i >= 0; i--) {
            SessionEvent event = entries.get(i).event();
            if (event instanceof SessionEvent.HistoryCleared) {
                return i + 1;
            }
            if (event instanceof SessionEvent.Compacted c) {
                for (int j = 0; j < entries.size(); j++) {
                    if (entries.get(j).sequence() >= c.keepFromSequence()) {
                        return j;
                    }
                }
            }
        }
        return 0;
    }

    /** 从后往前数消息，数够 keepRecent 后遇到的第一条用户消息作为保留部分的起点。 */
    private OptionalLong boundary(List<SessionEntry> entries, int start) {
        int counted = 0;
        for (int i = entries.size() - 1; i > start; i--) {
            SessionEvent event = entries.get(i).event();
            counted += isMessage(event) ? 1 : 0;
            if (counted >= settings.keepRecent() && event instanceof SessionEvent.UserMessage) {
                return OptionalLong.of(entries.get(i).sequence());
            }
        }
        return OptionalLong.empty();
    }

    private String summarize(String transcript) {
        ResolvedModel model = models.resolve(models.defaultModel());
        ChatRequest request = new ChatRequest(PROMPT, List.of(Message.user(transcript)), List.of(),
            Math.min(SUMMARY_TOKENS, model.info().maxOutputTokens()));
        String summary = model.model().stream(request, CancellationToken.NONE).collect(chunk -> { }).text().strip();
        if (summary.isEmpty()) {
            throw new IllegalStateException("模型返回了空摘要");
        }
        return summary;
    }

    private static String transcript(List<SessionEntry> entries, int start, long keepFrom) {
        StringBuilder out = new StringBuilder();
        for (SessionEntry entry : entries.subList(start, entries.size())) {
            if (entry.sequence() >= keepFrom) {
                break;
            }
            SessionEvent event = entry.event();
            if (event instanceof SessionEvent.Compacted c) {
                out.append("此前的摘要：").append(c.summary()).append('\n');
            } else if (event instanceof SessionEvent.UserMessage m) {
                out.append("用户：").append(snippet(m.text()));
                if (!m.attachments().isEmpty()) {
                    out.append("（附件：").append(m.attachments().stream().map(a -> a.name() + " " + a.path())
                        .collect(Collectors.joining("、"))).append('）');
                }
                out.append('\n');
            } else if (event instanceof SessionEvent.AssistantMessage m && !m.text().isEmpty()) {
                out.append("助手：").append(snippet(m.text())).append('\n');
            } else if (event instanceof SessionEvent.ToolCallFinished m) {
                out.append("工具 ").append(m.toolName()).append("：").append(snippet(m.result().output())).append('\n');
            }
        }
        return out.toString();
    }

    private static int countMessages(List<SessionEntry> entries, long keepFrom) {
        return (int) entries.stream().filter(e -> e.sequence() >= keepFrom && isMessage(e.event())).count();
    }

    private static boolean isMessage(SessionEvent event) {
        return event instanceof SessionEvent.UserMessage || event instanceof SessionEvent.ToolCallFinished
            || event instanceof SessionEvent.AssistantMessage m && (!m.text().isEmpty() || !m.toolCalls().isEmpty());
    }

    private static String snippet(String text) {
        return text.length() > SNIPPET ? text.substring(0, SNIPPET) + "…" : text;
    }
}
