import { useEffect, useState } from "react";
import { deleteCase, getAnalysis, listCases, saveCase, type CaseList, type SaveCaseForm } from "../api/camera";
import "./sections.css";

const EMPTY: SaveCaseForm = {
  analysisId: "",
  id: "",
  title: "",
  category: "",
  cause: "",
  module: "",
  rootCause: "",
  fix: "",
  confirmedBy: "",
  question: "",
  includeLogs: true,
  keyEvidence: [],
};

/**
 * Camera 案例库：查清根因后，用 camera Agent 报告底部的 analysis_id 把这次分析存成案例。
 * 错误特征由代码从日志生成，根因、修复由人填写确认。以后的分析会自动和这些案例比对。
 */
export function CameraCases() {
  const [data, setData] = useState<CaseList>();
  const [form, setForm] = useState<SaveCaseForm>(EMPTY);
  const [evidenceText, setEvidenceText] = useState("");
  const [loaded, setLoaded] = useState<string>();
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState<{ ok: boolean; text: string }>();

  async function refresh() {
    try {
      setData(await listCases());
    } catch (e) {
      setMessage({ ok: false, text: e instanceof Error ? e.message : String(e) });
    }
  }

  useEffect(() => {
    void refresh();
  }, []);

  function set(change: Partial<SaveCaseForm>) {
    setForm((f) => ({ ...f, ...change }));
  }

  async function load() {
    if (!form.analysisId.trim()) return setMessage({ ok: false, text: "请填写 analysis_id（在 camera Agent 报告的最底部）" });
    setBusy(true);
    setMessage(undefined);
    try {
      const a = await getAnalysis(form.analysisId);
      set({ category: a.category, cause: a.cause, module: a.module, rootCause: a.rootCause, question: a.question });
      setLoaded(`日志：${a.files.join("、")}；特征信号：${a.signals.join("、") || "（无）"}`);
    } catch (e) {
      setMessage({ ok: false, text: e instanceof Error ? e.message : String(e) });
    } finally {
      setBusy(false);
    }
  }

  async function submit() {
    setBusy(true);
    setMessage(undefined);
    try {
      const keyEvidence = evidenceText.split("\n").map((l) => l.trim()).filter(Boolean);
      const saved = await saveCase({ ...form, keyEvidence });
      setMessage({ ok: true, text: `已保存案例 ${saved.id}` });
      setForm(EMPTY);
      setEvidenceText("");
      setLoaded(undefined);
      await refresh();
    } catch (e) {
      setMessage({ ok: false, text: e instanceof Error ? e.message : String(e) });
    } finally {
      setBusy(false);
    }
  }

  async function remove(id: string) {
    setBusy(true);
    try {
      await deleteCase(id);
      await refresh();
    } finally {
      setBusy(false);
    }
  }

  const causes = data?.causes ?? [];

  return (
    <div className="section-stack">
      <div className="provider-editor">
        <div className="card-title">
          <h4>从一次分析保存案例</h4>
          <p>只保存查清了真实根因的 bug。错误特征由代码从日志生成，下面填写确认后的结论</p>
        </div>
        <div className="form-grid">
          <label>
            analysis_id
            <span className="inline-field">
              <input value={form.analysisId} onChange={(e) => set({ analysisId: e.target.value })} placeholder="报告底部的 8 位 id" />
              <button type="button" className="btn" disabled={busy} onClick={() => void load()}>
                读取
              </button>
            </span>
          </label>
          <label>
            案例编号
            <input value={form.id} onChange={(e) => set({ id: e.target.value })} placeholder="CR-123456" />
          </label>
          {loaded && <p className="settings-hint wide-row">{loaded}</p>}
          <label className="wide">
            标题
            <input value={form.title} onChange={(e) => set({ title: e.target.value })} placeholder="4K60 录像预览卡住" />
          </label>
          <label>
            根因分类
            <select
              value={form.cause}
              onChange={(e) => {
                const c = causes.find((x) => x.id === e.target.value);
                set({ cause: e.target.value, category: c?.category ?? form.category, module: form.module || c?.module || "" });
              }}
            >
              <option value="">请选择</option>
              {causes.map((c) => (
                <option key={c.id} value={c.id} title={c.description}>
                  {c.id}
                </option>
              ))}
              <option value="other">other（以上都不是）</option>
            </select>
          </label>
          <label>
            问题类型
            <input value={form.category} onChange={(e) => set({ category: e.target.value })} placeholder="csi_rx" />
          </label>
          <label className="wide">
            模块
            <input value={form.module} onChange={(e) => set({ module: e.target.value })} placeholder="kernel/cam_isp/ife_csid" />
          </label>
          <label className="wide">
            确认后的根因
            <textarea rows={2} value={form.rootCause} onChange={(e) => set({ rootCause: e.target.value })} />
          </label>
          <label>
            修复链接
            <input value={form.fix} onChange={(e) => set({ fix: e.target.value })} placeholder="Gerrit / JIRA 链接" />
          </label>
          <label>
            确认人
            <input value={form.confirmedBy} onChange={(e) => set({ confirmedBy: e.target.value })} />
          </label>
          <label className="wide">
            现象描述
            <textarea rows={2} value={form.question} onChange={(e) => set({ question: e.target.value })} />
          </label>
          <label className="wide">
            关键证据（可选，每行一个正则，用于评测时检查有没有找到）
            <textarea rows={2} value={evidenceText} onChange={(e) => setEvidenceText(e.target.value)} placeholder="LANE1_FIFO_OVERFLOW" />
          </label>
        </div>
        <label className="check">
          <input type="checkbox" checked={form.includeLogs} onChange={(e) => set({ includeLogs: e.target.checked })} />
          保存日志摘录（只保留 camera 相关的行），这样这个案例也能当评测题。保存前请确认日志里没有不能外传的信息
        </label>
        {message && <p className={`banner ${message.ok ? "ok" : "bad"}`}>{message.text}</p>}
        <div className="editor-actions">
          <div className="grow" />
          <button type="button" className="btn primary" disabled={busy} onClick={() => void submit()}>
            保存案例
          </button>
        </div>
      </div>

      <div className="card">
        <div className="card-title">
          <h4>已有案例（{data?.cases.length ?? 0}）</h4>
          <p>
            目录：<code>{data?.directory ?? "…"}</code>。建议把它设成部门共用的 git 仓库（settings.yaml 的 plugins.camera.caseDirectory）
          </p>
        </div>
        {data && data.cases.length === 0 && <p className="muted">还没有案例</p>}
        {data?.cases.map((c) => (
          <div key={c.id} className="skill-row">
            <div className="skill-head">
              <b>{c.id}</b>
              <span className="chip-s">{c.cause}</span>
              <span className="muted">{c.title}</span>
              <div className="grow" />
              <button type="button" className="btn danger small" disabled={busy} onClick={() => void remove(c.id)}>
                删除
              </button>
            </div>
            <p>{c.rootCause}</p>
            <p className="obs-meta">
              {c.module || "（未填模块）"} · {c.confirmedBy || "未署名"} · {c.created}
              {c.fix && (
                <>
                  {" · "}
                  {c.fix}
                </>
              )}
            </p>
            <p className="obs-meta">特征：{c.signals.join("、") || "（无）"}</p>
          </div>
        ))}
      </div>
    </div>
  );
}
