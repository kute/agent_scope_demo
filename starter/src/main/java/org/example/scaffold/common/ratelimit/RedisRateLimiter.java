package org.example.scaffold.common.ratelimit;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import redis.clients.jedis.UnifiedJedis;

/**
 * Redis 滑动窗口限流实现：通过 Lua 脚本原子完成过期清理、计数与写入，支持多节点共享。
 *
 * <p>脚本以毫秒时间戳作为 score 存入 ZSET，每次仅清理窗口外成员并判断数量上限；
 * 返回 1 表示允许，0 表示超限。时间戳由调用方传入，多节点部署应保证节点时钟同步（NTP）。
 */
public class RedisRateLimiter implements RateLimiter {

    private static final String SCRIPT = """
            local key = KEYS[1]
            local now = tonumber(ARGV[1])
            local window = tonumber(ARGV[2])
            local limit = tonumber(ARGV[3])
            local member = ARGV[4]
            local cutoff = now - window
            redis.call('ZREMRANGEBYSCORE', key, '-inf', cutoff)
            local current = redis.call('ZCARD', key)
            if current >= limit then
              return 0
            end
            redis.call('ZADD', key, now, member)
            redis.call('PEXPIRE', key, window)
            return 1
            """;

    private final UnifiedJedis jedis;
    private final String keyPrefix;

    /**
     * 创建 Redis 限流器。
     *
     * @param jedis     Redis 客户端
     * @param keyPrefix 键前缀（如 {@code agentscope:}）
     */
    public RedisRateLimiter(UnifiedJedis jedis, String keyPrefix) {
        this.jedis = Objects.requireNonNull(jedis, "jedis 不能为空");
        this.keyPrefix = keyPrefix == null ? "" : keyPrefix;
    }

    @Override
    public boolean tryAcquire(String key, int limit, Duration window, long nowMillis) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("限流 key 不能为空");
        }
        if (limit < 1 || window == null || window.isNegative() || window.isZero()) {
            throw new IllegalArgumentException("限流参数非法");
        }
        String redisKey = keyPrefix + "rate-limit:" + key;
        String member = nowMillis + ":" + UUID.randomUUID();
        Object result = jedis.eval(
                SCRIPT,
                List.of(redisKey),
                List.of(
                        Long.toString(nowMillis),
                        Long.toString(window.toMillis()),
                        Integer.toString(limit),
                        member));
        return result instanceof Number number && number.longValue() == 1L;
    }
}
