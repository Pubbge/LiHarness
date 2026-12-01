import { create } from "zustand";

export type ThemeMode = "light" | "dark" | "system";

const KEY = "liharness.theme";

function load(): ThemeMode {
  try {
    const v = localStorage.getItem(KEY);
    if (v === "light" || v === "dark" || v === "system") return v;
  } catch {
    // 读不到就用默认值
  }
  return "system";
}

/** 把主题写到 <html data-theme="…">，CSS 里按它切换颜色变量 */
function applyToDocument(mode: ThemeMode) {
  const dark = mode === "dark" || (mode === "system" && window.matchMedia?.("(prefers-color-scheme: dark)").matches);
  document.documentElement.dataset.theme = dark ? "dark" : "light";
}

/** 外观设置。只是界面偏好，存在本机（localStorage），不经过后端 */
export const useTheme = create<{ mode: ThemeMode; setMode: (m: ThemeMode) => void }>((set) => ({
  mode: load(),
  setMode: (mode) => {
    try {
      localStorage.setItem(KEY, mode);
    } catch {
      // 存不下也不影响这次使用
    }
    applyToDocument(mode);
    set({ mode });
  },
}));

/** 启动时调用一次；“跟随系统”时，系统切换深浅色也跟着变 */
export function initTheme() {
  applyToDocument(useTheme.getState().mode);
  window.matchMedia?.("(prefers-color-scheme: dark)").addEventListener?.("change", () => {
    if (useTheme.getState().mode === "system") applyToDocument("system");
  });
}
