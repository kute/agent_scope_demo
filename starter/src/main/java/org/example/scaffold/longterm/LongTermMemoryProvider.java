package org.example.scaffold.longterm;

import io.agentscope.core.memory.LongTermMemory;

/**
 * 外部长期记忆提供方 SPI：按用户返回隔离的长期记忆实例。
 */
public interface LongTermMemoryProvider {

    /**
     * 获取指定用户的长期记忆实例。
     *
     * @param userId 用户标识
     * @return 长期记忆实例
     */
    LongTermMemory forUser(String userId);
}
