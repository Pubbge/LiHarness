package com.pubbge.liharness.plugins.camera.cases;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 一张案例卡：一个已经查清根因、由人确认过的 bug。存成案例目录下的 case.yaml，
 * 和评测题的 answer.yaml 字段兼容，带上 logs/ 就能直接当评测题用。
 *
 * <pre>
 * id: CR-123456
 * title: 4K60 录像预览卡住
 * category: csi_rx
 * cause: csi_lane_overflow
 * module: kernel/cam_isp/ife_csid
 * root_cause: 4K60 下 CSID 时钟投票仍是 400MHz
 * fix: https://gerrit.example.com/c/123456
 * confirmed_by: 张三
 * created: 2026-12-07
 * key_evidence: ["LANE1_FIFO_OVERFLOW"]
 * signature:                       # 由代码从日志生成，用于匹配
 *   signals: [csid.lane_overflow, crm.sof_freeze]
 *   primary: csid.lane_overflow
 *   attrs: {csid: "1", lane: "1"}
 *   key_lines: ["...原始日志行..."]
 * </pre>
 */
public record CaseCard(String id, String title, String category, String cause, String module, String rootCause,
        String fix, String confirmedBy, String created, List<String> keyEvidence, CaseSignature signature) {

    public CaseCard {
        id = text(id);
        title = text(title);
        category = text(category);
        cause = text(cause);
        module = text(module);
        rootCause = text(rootCause);
        fix = text(fix);
        confirmedBy = text(confirmedBy);
        created = text(created);
        keyEvidence = keyEvidence == null ? List.of() : List.copyOf(keyEvidence);
        signature = signature == null ? new CaseSignature(Set.of(), "", Map.of(), List.of()) : signature;
    }

    /** 写成 YAML 用的结构，字段顺序固定，方便在 git 里看 diff。 */
    Map<String, Object> toYaml() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", id);
        map.put("title", title);
        map.put("category", category);
        map.put("cause", cause);
        map.put("module", module);
        map.put("root_cause", rootCause);
        map.put("fix", fix);
        map.put("confirmed_by", confirmedBy);
        map.put("created", created);
        map.put("key_evidence", new ArrayList<>(keyEvidence));
        Map<String, Object> sig = new LinkedHashMap<>();
        sig.put("signals", new ArrayList<>(new TreeSet<>(signature.signals())));
        sig.put("primary", signature.primary());
        sig.put("attrs", new TreeMap<>(signature.attrs()));
        sig.put("key_lines", new ArrayList<>(signature.keyLines()));
        map.put("signature", sig);
        return map;
    }

    static CaseCard fromYaml(Map<?, ?> map, String fallbackId) {
        Map<?, ?> sig = map.get("signature") instanceof Map<?, ?> m ? m : Map.of();
        Map<String, String> attrs = new LinkedHashMap<>();
        if (sig.get("attrs") instanceof Map<?, ?> a) {
            a.forEach((k, v) -> attrs.put(String.valueOf(k), String.valueOf(v)));
        }
        String id = text(map.get("id"));
        return new CaseCard(id.isEmpty() ? fallbackId : id, text(map.get("title")), text(map.get("category")),
            text(map.get("cause")), text(map.get("module")), text(map.get("root_cause")), text(map.get("fix")),
            text(map.get("confirmed_by")), text(map.get("created")), list(map.get("key_evidence")),
            new CaseSignature(Set.copyOf(list(sig.get("signals"))), text(sig.get("primary")), attrs, list(sig.get("key_lines"))));
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).strip();
    }

    private static List<String> list(Object value) {
        if (value instanceof Collection<?> items) {
            return items.stream().map(String::valueOf).toList();
        }
        return value == null || String.valueOf(value).isBlank() ? List.of() : List.of(String.valueOf(value));
    }
}
