package org.example.scaffold.longterm;

import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.properties.LongTermMemoryProperties;
import org.example.scaffold.runtime.contract.MiddlewareExtension;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 长期记忆装配：启用后创建 Mem0 提供方并挂载检索/记录中间件。
 */
@Configuration
@Slf4j
public class LongTermMemoryConfiguration {

    /** 创建 Mem0 长期记忆提供方（按 userId 有界缓存）。 */
    @Bean
    @ConditionalOnProperty(prefix = "demo.agent.long-term-memory", name = "enabled",
            havingValue = "true")
    public LongTermMemoryProvider longTermMemoryProvider(LongTermMemoryProperties properties) {
        log.info("[mem0] 启用长期记忆：provider={}，mode={}，apiType={}",
                properties.getProvider(), properties.getMode(), properties.getApiType());
        return new Mem0LongTermMemoryProvider(properties);
    }

    /** 创建长期记忆中间件扩展。 */
    @Bean
    @ConditionalOnProperty(prefix = "demo.agent.long-term-memory", name = "enabled",
            havingValue = "true")
    public MiddlewareExtension longTermMemoryMiddleware(
            LongTermMemoryProvider provider, LongTermMemoryProperties properties) {
        LongTermMemoryMiddleware middleware = new LongTermMemoryMiddleware(provider, properties);
        return () -> middleware;
    }
}
