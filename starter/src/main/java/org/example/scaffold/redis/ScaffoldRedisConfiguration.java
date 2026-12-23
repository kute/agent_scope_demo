package org.example.scaffold.redis;

import io.agentscope.extensions.redis.RedisDistributedStore;
import io.agentscope.extensions.redis.state.RedisAgentStateStore;
import io.agentscope.harness.agent.DistributedStore;
import java.net.URI;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.properties.DistributedStoreProperties;
import org.example.scaffold.properties.ScaffoldRedisProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import redis.clients.jedis.JedisPooled;

/**
 * 脚手架 Redis 装配：共享 Jedis 客户端与可选的分布式存储。
 *
 * <p>默认不启用；启用后创建进程内共享的 {@link JedisPooled} 并执行 {@code PING} 校验，
 * 供限流、Redis 会话状态存储与分布式工作区/沙箱协调复用，避免重复建连。
 */
@Slf4j
@Configuration
@EnableConfigurationProperties({ScaffoldRedisProperties.class, DistributedStoreProperties.class})
public class ScaffoldRedisConfiguration {

    /**
     * 共享 Redis 客户端（仅在 {@code agentscope.redis.enabled=true} 时注册）。
     *
     * @param properties Redis 配置
     * @return Jedis 连接池客户端
     */
    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(prefix = "agentscope.redis", name = "enabled", havingValue = "true")
    public JedisPooled scaffoldJedisPooled(ScaffoldRedisProperties properties) {
        long timeoutMillis = properties.getConnectTimeout() == null
                ? 3000L
                : Math.max(1L, properties.getConnectTimeout().toMillis());
        JedisPooled jedis = new JedisPooled(
                URI.create(properties.getUri()), (int) Math.min(Integer.MAX_VALUE, timeoutMillis));
        try {
            jedis.ping();
        } catch (RuntimeException e) {
            if (properties.isFailFast()) {
                throw new IllegalStateException(
                        "Redis 连接失败，请检查 agentscope.redis.uri 与网络：uri 配置存在="
                                + (properties.getUri() != null && !properties.getUri().isBlank()),
                        e);
            }
            log.warn("[redis] 启动校验失败，按 failFast=false 继续启动：error={}",
                    e.getClass().getSimpleName());
        }
        log.info("[redis] Redis 客户端就绪：keyPrefix={}，keyLayout={}",
                properties.getKeyPrefix(), properties.getKeyLayoutVersion());
        return jedis;
    }

    /**
     * 分布式存储：基于共享 Redis 客户端提供 BaseStore、沙箱快照与并发锁。
     *
     * @param jedis 共享 Redis 客户端
     * @param redisProperties Redis 配置
     * @return DistributedStore
     */
    @Bean
    @ConditionalOnBean(JedisPooled.class)
    @ConditionalOnProperty(prefix = "agentscope.distributed", name = "enabled", havingValue = "true")
    public DistributedStore distributedStore(
            JedisPooled jedis, ScaffoldRedisProperties redisProperties) {
        RedisAgentStateStore.KeyLayoutVersion layout =
                RedisAgentStateStore.KeyLayoutVersion.valueOf(redisProperties.getKeyLayoutVersion());
        DistributedStore store = RedisDistributedStore.fromJedis(
                jedis, redisProperties.getKeyPrefix(), layout);
        log.info("[redis] 分布式存储已启用：keyPrefix={}，keyLayout={}",
                redisProperties.getKeyPrefix(), layout);
        return store;
    }
}
