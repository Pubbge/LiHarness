package com.pubbge.liharness.plugins.shell;

import com.pubbge.liharness.cancel.CancelledException;
import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolApprovals;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolResult;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * 在工作区目录下执行命令，管道的各段依次执行，前一段的输出作为后一段的输入。
 * 只读白名单外的命令先通过 {@link ToolApprovals} 请用户批准。
 */
final class RunCommandTool implements Tool {

    private static final int DEFAULT_TIMEOUT_SECONDS = 10;
    private static final int MAX_TIMEOUT_SECONDS = 120;
    private static final int MAX_OUTPUT_CHARS = 8000;
    private static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");

    private final ToolApprovals approvals;

    RunCommandTool(ToolApprovals approvals) {
        this.approvals = approvals;
    }

    @Override
    public String name() {
        return "run_command";
    }

    @Override
    public String description() {
        return "在本机执行命令，工作目录是工作区。支持 | 管道（例如 ls src | head -5），不支持重定向和 &&。"
            + "只读命令（" + String.join(" ", CommandLine.READ_ONLY.stream().sorted().toList())
            + "）直接执行；其他命令会请用户批准，被拒绝后不要重复尝试同一命令。"
            + "需要现有工具做不到的事时，可以先用 fs_write 写脚本，再用本工具执行它。";
    }

    @Override
    public String parameters() {
        return """
            {"type":"object","properties":{
              "command":{"type":"string","description":"要执行的命令，例如 ls ~/Desktop"},
              "timeout":{"type":"integer","description":"超时秒数，默认 10，最多 120"}},
             "required":["command"]}""";
    }

    @Override
    public ToolResult invoke(ToolArguments arguments, ToolContext context) throws Exception {
        String command = arguments.string("command").strip();
        CommandLine line = CommandLine.parse(command);
        Optional<String> writable = line.firstWritable();
        if (writable.isPresent() && !approvals.request(context, name(), arguments.raw(),
                "命令 `" + writable.get() + "` 不在只读白名单内")) {
            return ToolResult.error("用户没有批准执行这条命令（或等待超时）。不要重复尝试同一命令；"
                + "改用白名单内的只读命令，或基于已有信息直接回答。");
        }
        long timeout = Math.min(MAX_TIMEOUT_SECONDS, Math.max(1, arguments.optionalInteger("timeout").orElse((long) DEFAULT_TIMEOUT_SECONDS)));
        byte[] input = null;
        int exitCode = 0;
        for (List<String> segment : line.segments()) {
            Process process = new ProcessBuilder(argv(segment))
                .directory(context.workspace().toFile())
                .redirectErrorStream(true)
                .start();
            CompletableFuture<byte[]> output = CompletableFuture.supplyAsync(() -> readAll(process.getInputStream()));
            try (OutputStream stdin = process.getOutputStream()) {
                if (input != null) {
                    stdin.write(input);
                }
            } catch (IOException e) {
                // 命令不读取输入时关闭管道会失败，忽略即可
            }
            if (!waitFor(process, timeout, context)) {
                process.destroyForcibly();
                return ToolResult.error("命令超时（" + timeout + " 秒），可以用 timeout 参数调大");
            }
            input = output.join();
            exitCode = process.exitValue();
        }
        String text = decode(input).strip();
        if (exitCode != 0) {
            return ToolResult.error("命令退出码 " + exitCode + (text.isEmpty() ? "" : "：\n" + truncate(text)));
        }
        return ToolResult.ok(text.isEmpty() ? "（没有输出）" : truncate(text));
    }

    private static List<String> argv(List<String> segment) {
        if (!WINDOWS) {
            return segment;
        }
        List<String> wrapped = new ArrayList<>(List.of("cmd.exe", "/c"));
        wrapped.addAll(segment);
        return wrapped;
    }

    /** 每 100 毫秒检查一次取消，取消时结束进程。 */
    private static boolean waitFor(Process process, long timeoutSeconds, ToolContext context) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        while (!process.waitFor(100, TimeUnit.MILLISECONDS)) {
            if (context.cancel().isCancelled()) {
                process.destroyForcibly();
                throw new CancelledException();
            }
            if (System.nanoTime() > deadline) {
                return false;
            }
        }
        return true;
    }

    private static byte[] readAll(InputStream stream) {
        try (stream) {
            return stream.readAllBytes();
        } catch (IOException e) {
            return new byte[0];
        }
    }

    /** Windows 命令行默认用系统代码页（如 GBK）输出，UTF-8 解码出乱码时改用系统编码。 */
    private static String decode(byte[] bytes) {
        String utf8 = new String(bytes, StandardCharsets.UTF_8);
        return utf8.contains("�") ? new String(bytes, Charset.defaultCharset()) : utf8;
    }

    private static String truncate(String text) {
        return text.length() > MAX_OUTPUT_CHARS ? text.substring(0, MAX_OUTPUT_CHARS) + "\n…（输出过长，已截断）" : text;
    }
}
