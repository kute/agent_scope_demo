package org.example.scaffold.common.ratelimit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import redis.clients.jedis.UnifiedJedis;

/** 限流器测试：内存滑动窗口与 Redis Lua 脚本调用。 */
class RateLimiterTest {

    @Test
    void inMemoryShouldEnforceSlidingWindow() {
        InMemoryRateLimiter limiter = new InMemoryRateLimiter();
        assertTrue(limiter.tryAcquire("u-1", 2, Duration.ofSeconds(10), 1000L));
        assertTrue(limiter.tryAcquire("u-1", 2, Duration.ofSeconds(10), 2000L));
        assertFalse(limiter.tryAcquire("u-1", 2, Duration.ofSeconds(10), 3000L));
        // 窗口滑过后旧记录过期，可再次获取。
        assertTrue(limiter.tryAcquire("u-1", 2, Duration.ofSeconds(10), 12000L));
        assertTrue(limiter.tryAcquire("u-2", 1, Duration.ofSeconds(10), 3000L));
        assertThrows(IllegalArgumentException.class,
                () -> limiter.tryAcquire(" ", 1, Duration.ofSeconds(1), 0L));
        assertThrows(IllegalArgumentException.class,
                () -> limiter.tryAcquire("k", 0, Duration.ofSeconds(1), 0L));
    }

    @Test
    void redisShouldUsePrefixedKeyAndReturnEvalResult() {
        UnifiedJedis jedis = mock(UnifiedJedis.class);
        when(jedis.eval(anyString(), anyList(), anyList())).thenReturn(1L, 0L);
        RedisRateLimiter limiter = new RedisRateLimiter(jedis, "agentscope:");

        assertTrue(limiter.tryAcquire("u-1", 2, Duration.ofSeconds(60), 1000L));
        assertFalse(limiter.tryAcquire("u-1", 2, Duration.ofSeconds(60), 1001L));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<String>> keys = ArgumentCaptor.forClass(List.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<String>> args = ArgumentCaptor.forClass(List.class);
        verify(jedis, org.mockito.Mockito.times(2)).eval(anyString(), keys.capture(), args.capture());
        assertTrue(keys.getAllValues().get(0).get(0).startsWith("agentscope:rate-limit:u-1"));
        assertTrue(args.getAllValues().get(0).contains("1000"));
        assertTrue(args.getAllValues().get(0).contains("60000"));
        assertTrue(args.getAllValues().get(0).contains("2"));
    }
}
