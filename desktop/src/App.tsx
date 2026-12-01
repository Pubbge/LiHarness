import { useEffect, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { listen, type UnlistenFn } from "@tauri-apps/api/event";
import type { BackendStatus } from "./api/types";
import { Chat } from "./Chat";
import { Logo } from "./components/Icon";
import "./App.css";

export default function App() {
  const [status, setStatus] = useState<BackendStatus>({ state: "starting" });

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

  if (status.state !== "ready") return <Splash status={status} />;

  return (
    <div className="app">
      <Chat />
    </div>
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
