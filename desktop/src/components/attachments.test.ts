import { describe, expect, it } from "vitest";
import { canSend, fileBadge, formatSize, type PendingAttachment } from "./attachments";

const ready: PendingAttachment = { key: "a", name: "a.txt", size: 1, status: "ready", id: "1" };
const uploading: PendingAttachment = { key: "b", name: "b.txt", size: 1, status: "uploading" };
const failed: PendingAttachment = { key: "c", name: "c.txt", size: 1, status: "error", error: "x" };

describe("canSend", () => {
  it("allows text-only, attachment-only, and waits for uploads", () => {
    expect(canSend("hi", [])).toBe(true);
    expect(canSend("  ", [ready])).toBe(true);
    expect(canSend("hi", [ready, uploading])).toBe(false);
    expect(canSend("", [failed])).toBe(false);
    expect(canSend("", [])).toBe(false);
  });
});

describe("formatSize / fileBadge", () => {
  it("formats sizes and badges", () => {
    expect(formatSize(512)).toBe("512 B");
    expect(formatSize(1536)).toBe("1.5 KB");
    expect(formatSize(2 * 1024 * 1024)).toBe("2 MB");
    expect(fileBadge("photo.JPG")).toBe("图片");
    expect(fileBadge("main.java")).toBe("JAVA");
    expect(fileBadge("Makefile")).toBe("文件");
  });
});
