package com.pubbge.liharness.plugins.camera.model;

/** 日志来自 camera 栈的哪一层。 */
public enum Layer {
    /** 内核驱动（KMD）：CAM_ERR / CAM_INFO 开头的 dmesg */
    KERNEL,
    /** CamX（UMD）：logcat 标签 CamX */
    CAMX,
    /** CHI-CDK：logcat 标签 CHIUSECASE 等 */
    CHI,
    /** Android 相机框架：cameraserver（Camera3-Device、CameraService……） */
    FRAMEWORK,
    /** 显示与 buffer 队列：SurfaceFlinger、BufferQueue、BLASTBufferQueue、Surface */
    DISPLAY,
    /** native crash：tombstone、libc 的 Fatal signal、crash_dump */
    CRASH,
    OTHER
}
