/** 输入框附件用到的纯函数，不依赖界面，方便测试 */

/** 输入框里一个待发送的附件。上传完成前没有 id */
export type PendingAttachment = {
  key: string;
  name: string;
  size: number;
  status: "uploading" | "ready" | "error";
  id?: string;
  error?: string;
};

/** 单个文件上限，和后端 spring.servlet.multipart.max-file-size 保持一致 */
export const MAX_ATTACHMENT_BYTES = 300 * 1024 * 1024;
/** 一条消息最多带的附件数，和后端 AttachmentController.MAX_FILES 保持一致 */
export const MAX_ATTACHMENTS = 20;

/** 1536 → "1.5 KB" */
export function formatSize(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1).replace(/\.0$/, "")} KB`;
  return `${(bytes / 1024 / 1024).toFixed(1).replace(/\.0$/, "")} MB`;
}

/** 能不能发送：有文字或有附件，且没有还在上传的附件 */
export function canSend(text: string, pending: PendingAttachment[]): boolean {
  if (pending.some((p) => p.status === "uploading")) return false;
  return text.trim().length > 0 || pending.some((p) => p.status === "ready");
}

/** 按类型给附件标签选一个短标记 */
export function fileBadge(name: string): string {
  const ext = name.includes(".") ? name.slice(name.lastIndexOf(".") + 1).toLowerCase() : "";
  if (["png", "jpg", "jpeg", "gif", "webp"].includes(ext)) return "图片";
  return ext ? ext.toUpperCase().slice(0, 4) : "文件";
}
