package org.example.scaffold.common.ratelimit;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * 进程内滑动窗口限流实现：按 key 保存时间戳队列，单节点有效。
 *
 * <p>用于本地开发与单元测试；多节点部署请切换为 Redis 实现。
 */
public class InMemoryRateLimiter implements RateLimiter {

    private final ConcurrentMap<String, Deque<Long>> timestamps = new ConcurrentHashMap<>();

    @Override
    public boolean tryAcquire(String key, int limit, Duration window, long nowMillis) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("限流 key 不能为空");
        }
        if (limit < 1 || window == null || window.isNegative() || window.isZero()) {
            throw new IllegalArgumentException("限流参数非法");
        }
        Deque<Long> queue = timestamps.computeIfAbsent(key, ignored -> new ArrayDeque<>());
        long cutoff = nowMillis - window.toMillis();
        synchronized (queue) {
            while (!queue.isEmpty() && queue.peekFirst() <= cutoff) {
                queue.removeFirst();
            }
            if (queue.size() >= limit) {
                return false;
            }
            queue.addLast(nowMillis);
            return true;
        }
    }
}
