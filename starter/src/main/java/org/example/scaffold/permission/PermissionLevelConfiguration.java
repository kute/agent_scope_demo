package org.example.scaffold.permission;

import io.agentscope.core.permission.PermissionContextState;
import org.example.scaffold.persistence.PermissionStateStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 聊天页权限档位装配。
 *
 * <p>默认权限模板由演示层提供（{@link PermissionContextState} Bean）；未提供时档位服务仍可工作，
 * 只是没有可恢复的模板 ASK / DENY 规则。
 */
@Configuration
public class PermissionLevelConfiguration {

    /**
     * 会话权限档位服务。
     *
     * @param permissionStore  会话权限状态存储
     * @param templateProvider 默认权限模板（可选）
     * @return SessionPermissionService
     */
    @Bean
    public SessionPermissionService sessionPermissionService(
            PermissionStateStore permissionStore,
            ObjectProvider<PermissionContextState> templateProvider) {
        return new SessionPermissionService(permissionStore, templateProvider.getIfAvailable());
    }
}
