import { useEffect, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { listen, type UnlistenFn } from "@tauri-apps/api/event";
import type { BackendStatus } from "./api/types";
import { getModels, selectModel, type ModelsOverview } from "./api/models";
import { Chat } from "./Chat";
import { Logo } from "./components/Icon";
import { Sidebar } from "./components/Sidebar";
import { Observe } from "./observe/Observe";
import { SettingsPage } from "./settings/SettingsPage";
import { useSessions } from "./state/sessions";
import "./App.css";

const OBSERVE_WIDTH = { min: 300, max: 640, initial: 380 };

export default function App() {
  const [status, setStatus] = useState<BackendStatus>({ state: "starting" });
  // 模型设置：输入框的模型选择器和设置页共用一份，任何一边改了另一边马上看到
  const [models, setModels] = useState<ModelsOverview>();
  const [settingsOpen, setSettingsOpen] = useState(false);
  const [collapsed, setCollapsed] = useState(false);
  const [modelError, setModelError] = useState<string>();
  const [observeWidth, setObserveWidth] = useState(OBSERVE_WIDTH.initial);
  const ready = status.state === "ready";
  const { refreshList, refreshPanels } = useSessions();

  // 后端就绪后读一次；窗口重新获得焦点时再读一次（你可能刚用编辑器改过 settings.yaml）
  useEffect(() => {
    if (!ready) return;
    const load = () => {
      getModels().then(setModels).catch((e) => setModelError(String(e)));
      void refreshPanels();
    };
    load();
    void refreshList();
    window.addEventListener("focus", load);
    return () => window.removeEventListener("focus", load);
  }, [ready, refreshList, refreshPanels]);

  async function choose(model: string) {
    try {
      setModels(await selectModel(model));
      setModelError(undefined);
    } catch (e) {
      setModelError(e instanceof Error ? e.message : String(e));
    }
  }

  useEffect(() => {
    // disposed：组件是否已经卸载。开发模式下 React 的 StrictMode 会故意把 effect 执行两遍
    let disposed = false;
    let unlisten: UnlistenFn | undefined;
    (async () => {
      // 先订阅后端状态事件，再主动查一次当前状态，才不会错过“启动完成”的那一刻
      const off = await listen<BackendStatus>("backend://status", (e) => setStatus(e.payload));
      if (disposed) {
        off();
        return;
      }
      unlisten = off;
      const current = await invoke<BackendStatus>("backend_status");
      if (!disposed) setStatus(current);
    })();
    return () => {
      disposed = true;
      unlisten?.();
    };
  }, []);

  if (!ready) return <Splash status={status} />;

  if (settingsOpen) {
    return <SettingsPage models={models} status={status} onModelsChange={setModels} onClose={() => setSettingsOpen(false)} />;
  }

  return (
    <div className="app with-observe" style={{ ["--observe-width" as string]: `${observeWidth}px` }}>
      <Sidebar status={status} collapsed={collapsed} onToggle={() => setCollapsed((v) => !v)} onOpenSettings={() => setSettingsOpen(true)} />
      <Chat
        models={models}
        modelError={modelError}
        onModelsChange={setModels}
        onSelectModel={(m) => void choose(m)}
        onOpenSettings={() => setSettingsOpen(true)}
      />
      <Resizer width={observeWidth} onResize={setObserveWidth} />
      <Observe />
    </div>
  );
}

/** 拖拽调整右侧观测面板的宽度 */
function Resizer({ width, onResize }: { width: number; onResize: (w: number) => void }) {
  const start = useRef<{ x: number; width: number } | null>(null);
  return (
    <div
      className="observe-resizer"
      title="拖动调整面板宽度"
      onPointerDown={(e) => {
        start.current = { x: e.clientX, width };
        e.currentTarget.setPointerCapture(e.pointerId);
      }}
      onPointerMove={(e) => {
        if (!start.current) return;
        const next = start.current.width + (start.current.x - e.clientX);
        onResize(Math.min(OBSERVE_WIDTH.max, Math.max(OBSERVE_WIDTH.min, next)));
      }}
      onPointerUp={() => {
        start.current = null;
      }}
    />
  );
}

/** 后端还没就绪时占满窗口的启动画面。界面上从不显示令牌 */
function Splash({ status }: { status: BackendStatus }) {
  return (
    <div className="splash">
      <Logo size={56} />
      <h1>LiHarness</h1>
      {status.state === "starting" && (
        <p>
          <span className="spinner" /> 正在启动后端…
        </p>
      )}
      {status.state === "failed" && <p className="splash-error">后端启动失败：{status.error}</p>}
      {status.state === "stopped" && <p>后端已停止</p>}
    </div>
  );
}
