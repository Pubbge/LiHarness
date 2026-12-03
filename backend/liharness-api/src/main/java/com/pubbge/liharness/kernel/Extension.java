package com.pubbge.liharness.kernel;

/** 可以注册到 {@link ExtensionPoint} 的对象。名字在同一个扩展点内唯一，用于查找和在界面上展示。 */
public interface Extension {

    String name();
}
