package org.example.scaffold.chat.session;

import org.example.scaffold.persistence.run.AgentRunStore;
import org.example.scaffold.persistence.session.ChatSessionStore;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * 会话管理装配：注册会话列表 / 新建 / 删除所需的业务服务。
 *
 * <p>与 {@link RetentionConfiguration}（保留清理，默认关闭）职责分离：本配置无条件生效，
 * 因为聊天页面与会话接口是脚手架的常驻能力。
 */
@Configuration
public class SessionConfiguration {

    /** 会话业务服务：列表、新建标识与删除。 */
    @Bean
    public ChatSessionService chatSessionService(
            ChatSessionStore sessionStore,
            AgentRunStore runStore,
            PlatformTransactionManager transactionManager) {
        return new ChatSessionService(sessionStore, runStore, transactionManager);
    }
}
