/**
 * 界面上已经留好入口、但还没实现的功能。
 *
 * 每一项对应路线图里的一章：做到那一章时，把对应的占位换成真正的实现，再从这里删掉。
 * 这样一眼就能看出“还有哪些按钮是空的”。
 */
export const PLANNED = {
  attachments: { label: "添加附件", chapter: null, desc: "上传文件或图片给模型看" },
  workspace: { label: "工作区", chapter: "07", desc: "选择一个项目目录，工具只能读写这个目录里的文件" },
  reasoning: { label: "思考过程", chapter: "08", desc: "显示模型回答前的思考内容，可以折叠" },
  trace: { label: "执行轨迹", chapter: "09", desc: "按时间线查看每一步：调了哪个模型、哪个工具、耗时和用量" },
  diagnostics: { label: "诊断", chapter: "09", desc: "后端日志、运行环境，一键复制给别人排查问题" },
  approval: { label: "审批模式", chapter: "10", desc: "执行命令、改文件前是否需要你确认（每次询问 / 自动允许 / 只读）" },
  permissions: { label: "权限", chapter: "10", desc: "按规则允许、询问或拒绝工具调用；危险命令一律拦截" },
  sessionStore: { label: "会话持久化", chapter: "11", desc: "会话保存到磁盘，重启应用后还在" },
  usage: { label: "上下文用量", chapter: "12", desc: "显示当前对话占了多少上下文，快满时自动压缩" },
  skills: { label: "技能", chapter: "13", desc: "按 SKILL.md 说明完成特定任务，用到时才加载" },
  mcp: { label: "MCP 服务器", chapter: "14", desc: "连接外部 MCP 服务器，使用它们提供的工具" },
  plugins: { label: "插件", chapter: "16–18", desc: "安装、启用、停用插件，从插件市场下载" },
} as const;

export type PlannedFeature = keyof typeof PLANNED;

/** 鼠标悬停时的提示文字，比如“审批模式 · 第 10 章实现” */
export function plannedHint(f: PlannedFeature): string {
  const p = PLANNED[f];
  return p.chapter ? `${p.label} · 第 ${p.chapter} 章实现` : `${p.label} · 暂未支持`;
}
