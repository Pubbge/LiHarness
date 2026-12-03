package com.pubbge.liharness.plugins.skills;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import com.pubbge.liharness.observe.Inspector;
import com.pubbge.liharness.prompt.PromptContext;
import com.pubbge.liharness.prompt.PromptSection;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.SessionEntry;
import com.pubbge.liharness.session.SessionEvent;
import com.pubbge.liharness.session.Sessions;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 技能的渐进式披露：系统提示词里始终只有技能清单（名字和用途），用户输入命中某个技能的触发词时，
 * 记一条 {@link SessionEvent.SkillActivated}，本回合的系统提示词再加上这个技能的全文。
 * 不相关的指令从不占用上下文。
 *
 * <p>技能目录就是本插件的数据目录（{@code <数据目录>/plugins/skills/}），每个技能一个子目录，
 * 里面放 SKILL.md。修改技能文件后重新启用本插件即可生效。
 */
public final class SkillsPlugin implements Plugin {

    @Override
    public String id() {
        return "skills";
    }

    @Override
    public String description() {
        return "按需加载 SKILL.md 技能说明";
    }

    @Override
    public Set<Class<?>> requires() {
        return Set.of(Sessions.class);
    }

    @Override
    public void apply(PluginContext context) {
        Path directory = context.dataDirectory();
        SkillFiles.installSamples(directory);
        Map<String, Skill> skills = new LinkedHashMap<>();
        SkillFiles.load(directory).forEach(skill -> skills.put(skill.name(), skill));
        Sessions sessions = context.service(Sessions.class);

        context.on(SessionEntry.class, entry -> {
            if (entry.event() instanceof SessionEvent.UserMessage user) {
                sessions.find(entry.sessionId()).ifPresent(session -> activate(session, user.text(), skills));
            }
        });
        context.register(ExtensionPoints.PROMPT_SECTION, new Catalog(skills));
        context.register(ExtensionPoints.PROMPT_SECTION, new ActiveSkills(skills));
        context.register(ExtensionPoints.INSPECTOR, new Inspector() {
            @Override
            public String name() {
                return "skills";
            }

            @Override
            public Object inspect(String sessionId) {
                Set<String> active = sessionId == null ? Set.of()
                    : sessions.find(sessionId).map(SkillsPlugin::activatedInLatestTurn).orElse(Set.of());
                return skills.values().stream().map(s -> Map.of("name", s.name(), "description", s.description(),
                    "triggers", s.triggers(), "active", active.contains(s.name()))).toList();
            }
        });
    }

    private static void activate(Session session, String input, Map<String, Skill> skills) {
        for (Skill skill : skills.values()) {
            if (skill.matches(input)) {
                session.append(new SessionEvent.SkillActivated(skill.name(), skill.body().length()), null);
            }
        }
    }

    /** 最近一个回合激活的技能。 */
    static Set<String> activatedInLatestTurn(Session session) {
        List<SessionEntry> entries = session.entries();
        List<String> names = new ArrayList<>();
        for (int i = entries.size() - 1; i >= 0; i--) {
            SessionEvent event = entries.get(i).event();
            if (event instanceof SessionEvent.SkillActivated activated) {
                names.add(activated.name());
            } else if (event instanceof SessionEvent.TurnStarted) {
                break;
            }
        }
        return Set.copyOf(names);
    }

    /** 第一层：技能清单常驻系统提示词。 */
    private record Catalog(Map<String, Skill> skills) implements PromptSection {

        @Override
        public String name() {
            return "skill-catalog";
        }

        @Override
        public int order() {
            return 300;
        }

        @Override
        public Optional<String> render(PromptContext context) {
            if (skills.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of("可用技能（用户的输入命中触发词时会自动加载全文）：\n" + skills.values().stream()
                .map(s -> "- " + s.name() + "：" + s.description() + "（触发词：" + String.join("、", s.triggers()) + "）")
                .collect(Collectors.joining("\n")));
        }
    }

    /** 第二层：本回合激活的技能全文。 */
    private record ActiveSkills(Map<String, Skill> skills) implements PromptSection {

        @Override
        public String name() {
            return "active-skills";
        }

        @Override
        public int order() {
            return 310;
        }

        @Override
        public Optional<String> render(PromptContext context) {
            String text = activatedInLatestTurn(context.session()).stream()
                .map(skills::get)
                .filter(s -> s != null)
                .map(s -> "[已激活技能 " + s.name() + "]\n" + s.body())
                .collect(Collectors.joining("\n\n"));
            return text.isEmpty() ? Optional.empty() : Optional.of(text);
        }
    }
}
