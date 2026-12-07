package com.pubbge.liharness.plugins.camera.detect;

import com.pubbge.liharness.kernel.Extension;
import com.pubbge.liharness.plugins.camera.model.CameraLog;
import java.util.List;

/**
 * 在领域模型上判断一类问题。每个检测器只关心自己那一类，互不依赖；多个结论之间的主次由 {@link Diagnoser} 排定。
 *
 * <p>其他插件可以往 {@code CameraPlugin#DETECTOR} 扩展点注册新的检测器。
 */
public interface Detector extends Extension {

    List<Finding> detect(CameraLog log);
}
