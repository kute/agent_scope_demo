package org.example.scaffold.common.ratelimit;

import java.time.Duration;

/**
 * 通用限流扩展点：按业务 key 在固定时间窗口内限制调用次数。
 *
 * <p>实现必须保证单 key 内并发安全；返回 {@code true} 表示已占用一次配额，
 * 返回 {@code false} 表示达到上限。多节点部署时应替换为 Redis 实现。
 */
public interface RateLimiter {

    /**
     * 尝试占用一次配额。
     *
     * @param key       限流键（例如用户标识）
     * @param limit     窗口内最大次数
     * @param window    时间窗口
     * @param nowMillis 当前毫秒时间戳
     * @return 是否允许本次调用
     */
    boolean tryAcquire(String key, int limit, Duration window, long nowMillis);
}
