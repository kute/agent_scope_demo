package org.example.scaffold.chat.config;

import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.common.ratelimit.InMemoryRateLimiter;
import org.example.scaffold.common.ratelimit.RateLimiter;
import org.example.scaffold.common.ratelimit.RedisRateLimiter;
import org.example.scaffold.properties.RunProperties;
import org.example.scaffold.properties.ScaffoldRedisProperties;
import org.example.scaffold.redis.ScaffoldRedisConfiguration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import redis.clients.jedis.JedisPooled;

/**
 * 限流后端装配：按 {@code demo.run.rate-limit-backend} 选择内存或 Redis 实现。
 *
 * <p>选择 {@code redis} 时必须同时启用 {@code agentscope.redis.enabled=true} 且 Redis 可用，
 * 否则启动快速失败；默认 {@code memory} 保持与单机版本一致。
 */
@Slf4j
@Configuration
@Import(ScaffoldRedisConfiguration.class)
public class RateLimiterConfiguration {

    /**
     * 创建限流器 Bean。
     *
     * @param runProperties run 配置
     * @param jedisProvider Redis 客户端（可选）
     * @param redisProperties Redis 配置（可选）
     * @return RateLimiter
     */
    @Bean
    public RateLimiter rateLimiter(
            RunProperties runProperties,
            ObjectProvider<JedisPooled> jedisProvider,
            ObjectProvider<ScaffoldRedisProperties> redisProperties) {
        String backend = runProperties.getRateLimitBackend();
        if ("redis".equalsIgnoreCase(backend)) {
            JedisPooled jedis = jedisProvider.getIfAvailable();
            ScaffoldRedisProperties redis = redisProperties.getIfAvailable();
            if (jedis == null || redis == null || !redis.isEnabled()) {
                throw new IllegalStateException(
                        "demo.run.rate-limit-backend=redis 需要先启用 agentscope.redis.enabled=true 并配置可用 Redis");
            }
            log.info("[rate-limit] 使用 Redis 滑动窗口限流：keyPrefix={}", redis.getKeyPrefix());
            return new RedisRateLimiter(jedis, redis.getKeyPrefix());
        }
        log.info("[rate-limit] 使用进程内滑动窗口限流（单节点有效）");
        return new InMemoryRateLimiter();
    }
}
