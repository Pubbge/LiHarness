package com.pubbge.liharness.observe;

import com.pubbge.liharness.kernel.Extension;

/**
 * 为界面的观测面板提供一块数据，例如记忆、待办、技能、MCP 连接状态。
 * {@link #name()} 是面板中这一块的标识，返回值会被序列化为 JSON 原样交给前端。
 */
public interface Inspector extends Extension {

    /**
     * @param sessionId 当前查看的会话；没有打开任何会话时为 null
     */
    Object inspect(String sessionId);
}
