package org.example.scaffold.chat.session;

import org.example.scaffold.persistence.message.ConversationMessageStore;
import org.example.scaffold.persistence.run.AgentRunStore;
import org.example.scaffold.properties.RetentionProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 保留清理装配：仅当 {@code demo.retention.enabled=true} 时启用定时任务并注册清理服务。
 *
 * <p>默认关闭（{@code enabled=false}），关闭时不注册 Bean 也不开启 Spring 调度，
 * 对现有启动行为零影响。
 */
@Configuration
@ConditionalOnProperty(prefix = "demo.retention", name = "enabled", havingValue = "true")
@EnableScheduling
public class RetentionConfiguration {

    /** 会话数据保留清理服务（定时触发）。 */
    @Bean
    public SessionRetentionService sessionRetentionService(
            ConversationMessageStore messageStore,
            AgentRunStore runStore,
            RetentionProperties properties) {
        return new SessionRetentionService(messageStore, runStore, properties);
    }
}
