package com.pubbge.liharness.plugins.shell;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 解析模型给出的命令：按 {@code |} 拆成管道的各段，每段按空白拆成参数，支持单双引号，{@code ~} 展开为用户主目录。
 * 不经过 shell 执行，所以不存在命令注入；也因此不支持重定向、变量和 {@code &&}。
 */
record CommandLine(List<List<String>> segments) {

    /** 只读命令：直接执行，不需要批准。 */
    static final Set<String> READ_ONLY = Set.of("ls", "pwd", "cat", "head", "tail", "wc", "date", "whoami", "uname",
        "which", "echo", "find", "du", "df", "file", "env", "grep", "sort", "uniq", "cut", "tree", "stat",
        "dir", "type", "findstr", "where", "hostname");

    static CommandLine parse(String command) {
        List<List<String>> segments = new ArrayList<>();
        List<String> current = new ArrayList<>();
        StringBuilder word = new StringBuilder();
        boolean inWord = false;
        char quote = 0;
        for (char c : command.toCharArray()) {
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                } else {
                    word.append(c);
                }
            } else if (c == '\'' || c == '"') {
                quote = c;
                inWord = true;
            } else if (c == '|') {
                flush(current, word, inWord);
                inWord = false;
                segments.add(current);
                current = new ArrayList<>();
            } else if (Character.isWhitespace(c)) {
                flush(current, word, inWord);
                inWord = false;
            } else {
                word.append(c);
                inWord = true;
            }
        }
        if (quote != 0) {
            throw new IllegalArgumentException("引号没有闭合");
        }
        flush(current, word, inWord);
        segments.add(current);
        if (segments.stream().anyMatch(List::isEmpty)) {
            throw new IllegalArgumentException("命令为空，或管道两侧缺少命令");
        }
        return new CommandLine(segments);
    }

    /** 第一个不在只读白名单里的命令名；全部在白名单内时为 empty。 */
    Optional<String> firstWritable() {
        return segments.stream().map(s -> s.get(0)).filter(name -> !READ_ONLY.contains(name)).findFirst();
    }

    private static void flush(List<String> words, StringBuilder word, boolean inWord) {
        if (!inWord) {
            return;
        }
        String text = word.toString();
        String home = System.getProperty("user.home");
        words.add(text.equals("~") ? home : text.startsWith("~/") ? home + text.substring(1) : text);
        word.setLength(0);
    }
}
