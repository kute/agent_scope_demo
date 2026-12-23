package org.example.scaffold.model.broadcast;

/**
 * 模型配置变更广播扩展点。
 *
 * <p>默认提供空实现（单节点 / 内存队列）；Kafka 模式提供广播实现。
 * 实现必须保证发布失败不抛异常中断本地配置切换（仅记录告警）。
 */
public interface ModelConfigBroadcaster {

    /**
     * 广播一次配置变更事件。
     *
     * @param event 配置变更事件
     */
    void publish(ModelConfigEvent event);
}
