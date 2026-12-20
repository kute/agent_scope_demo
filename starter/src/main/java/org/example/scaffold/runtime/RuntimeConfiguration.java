package org.example.scaffold.runtime;

import io.agentscope.core.model.Model;
import io.agentscope.core.state.AgentStateStore;
import java.util.List;
import org.example.scaffold.component.compaction.CompactionConfiguration;
import org.example.scaffold.properties.AgentProperties;
import org.example.scaffold.runtime.contract.AgentBuilderExtension;
import org.example.scaffold.runtime.contract.AgentRuntime;
import org.example.scaffold.runtime.contract.MiddlewareExtension;
import org.example.scaffold.runtime.contract.ToolExtension;
import org.example.scaffold.workspace.WorkspaceInitializer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;

/**
 * 运行时装配：创建 {@link AgentFactory}、{@link AgentEventMapper} 与 {@link AgentRuntime}。
 *
 * <p>模型配置由 {@code modelConfigService} 在启动时从数据库/配置加载，因此 AgentFactory 必须先于
 * Agent 创建；这里用 {@code @DependsOn} 固定初始化顺序。
 */
@Configuration
public class RuntimeConfiguration {

    /**
     * 创建 Agent 工厂，注入所有 Extension。
     *
     * @param properties                     Agent 配置
     * @param compactionConfiguration        压缩配置工厂
     * @param agentModel                     可重载模型
     * @param agentStateStore                状态存储
     * @param workspaceInitializerProvider   工作区初始化钩子（可选）
     * @param toolExtensions               工具 Extension 列表（可为空）
     * @param middlewareExtensions         中间件 Extension 列表（可为空）
     * @param builderExtensions            Builder Extension 列表（可为空）
     * @return AgentFactory
     */
    @Bean
    @DependsOn("modelConfigService")
    public AgentFactory agentFactory(
            AgentProperties properties,
            CompactionConfiguration compactionConfiguration,
            Model agentModel,
            AgentStateStore agentStateStore,
            ObjectProvider<WorkspaceInitializer> workspaceInitializerProvider,
            List<ToolExtension> toolExtensions,
            List<MiddlewareExtension> middlewareExtensions,
            List<AgentBuilderExtension> builderExtensions) {
        return new AgentFactory(
                properties,
                compactionConfiguration,
                agentModel,
                agentStateStore,
                workspaceInitializerProvider,
                toolExtensions,
                middlewareExtensions,
                builderExtensions);
    }

    /**
     * 创建 SDK 事件映射器（无状态，单例复用）。
     *
     * @return AgentEventMapper
     */
    @Bean
    public AgentEventMapper agentEventMapper() {
        return new AgentEventMapper();
    }

    /**
     * 创建默认运行时门面。
     *
     * @param agentFactory     Agent 工厂
     * @param agentEventMapper 事件映射器
     * @return AgentRuntime
     */
    @Bean
    public AgentRuntime agentRuntime(AgentFactory agentFactory, AgentEventMapper agentEventMapper) {
        return new DefaultAgentRuntime(agentFactory, agentEventMapper);
    }
}
