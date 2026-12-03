package com.pubbge.liharness.plugins.filesystem;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;

/** 登记读、写、改、按名查找、按内容搜索五个文件工具。所有路径都限制在工作区内。 */
public final class FilesystemPlugin implements Plugin {

    @Override
    public String id() {
        return "filesystem";
    }

    @Override
    public String description() {
        return "读写和搜索工作区里的文件";
    }

    @Override
    public void apply(PluginContext context) {
        context.register(ExtensionPoints.TOOL, new ReadFileTool());
        context.register(ExtensionPoints.TOOL, new WriteFileTool());
        context.register(ExtensionPoints.TOOL, new EditFileTool());
        context.register(ExtensionPoints.TOOL, new GlobTool());
        context.register(ExtensionPoints.TOOL, new GrepTool());
    }
}
