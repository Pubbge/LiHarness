package com.pubbge.liharness.kernel;

import java.util.List;
import java.util.Optional;

/**
 * 某个扩展点当前生效的全部扩展。这是注册表的实时视图：插件启停之后，下一次调用就能看到变化。
 *
 * @param <T> 扩展的类型
 */
public interface Extensions<T extends Extension> {

    /** 当前全部扩展的快照，按注册顺序排列。 */
    List<T> all();

    Optional<T> find(String name);
}
