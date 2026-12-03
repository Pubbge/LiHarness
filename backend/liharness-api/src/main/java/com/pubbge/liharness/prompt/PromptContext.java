package com.pubbge.liharness.prompt;

import com.pubbge.liharness.session.Session;
import java.nio.file.Path;

/**
 * 组装系统提示词时可用的信息。
 *
 * @param agent        正在运行的 Agent 名
 * @param instructions 这个 Agent 角色定义里的说明，可能为空
 * @param session      当前会话，可以从中读取本回合的事件
 * @param input        本回合的用户输入
 */
public record PromptContext(String agent, String instructions, Path workspace, Session session, String input) {
}
