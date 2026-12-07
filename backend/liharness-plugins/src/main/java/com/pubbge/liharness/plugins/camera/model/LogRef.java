package com.pubbge.liharness.plugins.camera.model;

/**
 * 指向原始日志中的一行，是一切结论的证据单位。
 *
 * @param file 日志文件，相对本次分析的目录
 * @param line 行号，从 1 开始
 * @param text 这一行的原文（过长时截断）
 */
public record LogRef(String file, int line, String text) {

    static final int MAX_TEXT = 400;

    public LogRef {
        text = text == null ? "" : text.length() > MAX_TEXT ? text.substring(0, MAX_TEXT) + "…" : text;
    }

    /** 报告里引用的写法：文件:行号。 */
    public String location() {
        return file + ":" + line;
    }
}
