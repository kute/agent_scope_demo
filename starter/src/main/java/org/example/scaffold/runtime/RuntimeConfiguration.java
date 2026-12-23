package org.example.scaffold.runtime;

import io.agentscope.core.model.Model;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.harness.agent.DistributedStore;
import java.util.List;
import org.example.scaffold.admin.AdminConfigService;
import org.example.scaffold.admin.CustomRegistryService;
import org.example.scaffold.component.compaction.CompactionConfiguration;
import org.example.scaffold.properties.AgentProperties;
import org.example.scaffold.properties.CompactionProperties;
import org.example.scaffold.properties.FilesystemProperties;
import org.example.scaffold.properties.McpProperties;
import org.example.scaffold.runtime.contract.RequestToolProvider;
import org.example.scaffold.properties.SkillLearningProperties;
import org.example.scaffold.properties.ToolGroupProperties;
import org.example.scaffold.skill.SkillRepositoryRegistry;
import org.example.scaffold.runtime.contract.AgentBuilderExtension;
import org.example.scaffold.runtime.contract.AgentRuntime;
import org.example.scaffold.runtime.contract.MiddlewareExtension;
import org.example.scaffold.runtime.contract.ToolExtension;
import org.example.scaffold.workspace.WorkspaceInitializer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;
import org.springframework.web.reactive.function.client.WebClient;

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
            List<AgentBuilderExtension> builderExtensions,
            ObjectProvider<AdminConfigService> adminConfigProvider,
            ObjectProvider<CustomRegistryService> customRegistryProvider,
            ObjectProvider<WebClient.Builder> webClientBuilderProvider,
            CompactionProperties compactionProperties,
            ObjectProvider<FilesystemProperties> filesystemPropertiesProvider,
            ObjectProvider<DistributedStore> distributedStoreProvider,
            ObjectProvider<McpProperties> mcpPropertiesProvider,
            ObjectProvider<SkillRepositoryRegistry> skillRepositoryRegistryProvider,
            ObjectProvider<SkillLearningProperties> skillLearningPropertiesProvider,
            ObjectProvider<ToolGroupProperties> toolGroupPropertiesProvider) {
        AgentFactory factory = new AgentFactory(
                properties,
                compactionConfiguration,
                agentModel,
                agentStateStore,
                workspaceInitializerProvider,
                toolExtensions,
                middlewareExtensions,
                builderExtensions);
        // 管理后台覆盖项（系统提示词 / 压缩策略 / 工具与技能启停）在每次创建 Agent 时读取。
        factory.setAdminConfigService(adminConfigProvider.getIfAvailable());
        factory.setCompactionProperties(compactionProperties);
        // 管理后台自定义工具与技能（数据库）同样在每次创建 Agent 时读取。
        factory.setCustomRegistry(
                customRegistryProvider.getIfAvailable(), webClientBuilderProvider.getIfAvailable());
        // 文件系统模式/隔离维度与分布式存储；未配置时保持本地兼容逻辑。
        factory.setFilesystemConfiguration(
                filesystemPropertiesProvider.getIfAvailable(),
                distributedStoreProvider.getIfAvailable());
        // MCP 配置：启用时在启动期完成转换与校验，未启用时沿用工作区 tools.json。
        factory.setMcpProperties(mcpPropertiesProvider.getIfAvailable());
        // 技能市场与技能自学习：市场仓库共享读取，自学习配置在每个 Agent 构建时应用。
        factory.setSkillRepositoryRegistry(skillRepositoryRegistryProvider.getIfAvailable());
        factory.setSkillLearningProperties(skillLearningPropertiesProvider.getIfAvailable());
        factory.setToolGroupProperties(toolGroupPropertiesProvider.getIfAvailable());
        return factory;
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
     * 创建 ReAct 过程追踪侧通道收集器：追踪中间件写入、运行时排出，两者必须共用同一实例。
     *
     * @return ReActTraceCollector
     */
    @Bean
    public ReActTraceCollector reActTraceCollector() {
        return new ReActTraceCollector();
    }

    /**
     * 创建待确认工具调用查询服务（HITL）。
     *
     * @param agentStateStore 状态存储
     * @return 待确认查询服务
     */
    @Bean
    public PendingConfirmationService pendingConfirmationService(AgentStateStore agentStateStore) {
        return new PendingConfirmationService(agentStateStore);
    }

    /**
     * 创建待外部执行工具查询服务。
     *
     * @param agentStateStore 状态存储
     * @return 待外部执行查询服务
     */
    @Bean
    public PendingExternalExecutionService pendingExternalExecutionService(
            AgentStateStore agentStateStore) {
        return new PendingExternalExecutionService(agentStateStore);
    }

    /**
     * 创建默认运行时门面。
     *
     * @param agentFactory               Agent 工厂
     * @param agentEventMapper           事件映射器
     * @param traceCollector             ReAct 追踪收集器
     * @param pendingConfirmationService 待确认工具调用查询服务
     * @return AgentRuntime
     */
    @Bean
    public AgentRuntime agentRuntime(
            AgentFactory agentFactory,
            AgentEventMapper agentEventMapper,
            ReActTraceCollector traceCollector,
            PendingConfirmationService pendingConfirmationService,
            PendingExternalExecutionService pendingExternalExecutionService,
            ObjectProvider<RequestToolProvider> requestToolProviders) {
        return new DefaultAgentRuntime(
                agentFactory,
                agentEventMapper,
                traceCollector,
                pendingConfirmationService,
                pendingExternalExecutionService,
                requestToolProviders.orderedStream().toList());
    }
}
