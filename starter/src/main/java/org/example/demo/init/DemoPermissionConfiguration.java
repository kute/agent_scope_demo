package org.example.demo.init;

import io.agentscope.core.permission.PermissionContextState;
import java.nio.file.Path;
import org.example.scaffold.properties.AgentProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 演示初始化：提供示例用的默认权限模板 Bean。
 *
 * <p>该 Bean 属于演示层内容，实际生产中权限策略应由业务配置或配置中心统一下发；
 * 脚手架层（{@code PersistenceConfiguration}）只通过 {@code ObjectProvider} 可选消费该 Bean，
 * 未提供时使用“空规则 + DEFAULT 模式”的中性模板。
 */
@Configuration
public class DemoPermissionConfiguration {

    /**
     * 默认权限上下文：由 {@link DemoPermissionPolicy} 按 {@code demo.agent.permission-mode} 构建，
     * 仅在“新会话首次加载且权限表无记录”时作为初始权限使用。
     */
    @Bean
    public PermissionContextState permissionContextState(AgentProperties properties) {
        // 以应用启动目录作为演示项目目录，规范化成绝对路径后写入权限上下文的可访问工作目录。
        // 验证点：权限配置来自 Spring 属性（demo.agent.permission-mode），且能被 PersistenceConfiguration 的
        // ObjectProvider<PermissionContextState> 发现并作为新会话默认权限注入。
        Path projectDir = Path.of("").toAbsolutePath().normalize();
        // 调用演示权限模板构建 PermissionContextState：模式 + ALLOW/ASK 规则 + 额外工作目录。
        return DemoPermissionPolicy.create(properties.getPermissionMode(), projectDir);
    }
}
