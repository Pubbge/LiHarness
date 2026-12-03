package com.pubbge.liharness.kernel;

/**
 * 插件的配置节。配置变化时内核会重新应用插件，所以插件只需在 {@link Plugin#apply} 中读取。
 *
 * <p>配置中可以用 {@code ${credential:键}} 引用 {@link Credentials} 中的密钥，用 {@code ${env:变量名}} 引用环境变量。
 * {@link #bind} 不会替换它们；插件在真正使用某个值时调用 {@link #resolve}，这样一项缺失不会拖累其他项。
 */
public interface PluginConfig {

    /** 这一节不存在或为空。 */
    boolean isEmpty();

    /**
     * 把整节配置绑定到 record 上。缺失的字段为 null 或基本类型的零值，未知字段忽略。
     *
     * @throws ConfigurationException 配置与类型不匹配
     */
    <T> T bind(Class<T> type);

    /**
     * 替换文本中的占位符。
     *
     * @throws ConfigurationException 引用的密钥或环境变量不存在，消息中给出缺少的名字
     */
    String resolve(String text);
}
