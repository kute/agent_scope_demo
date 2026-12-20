package org.example.scaffold.runtime;

import io.agentscope.core.model.Model;
import io.agentscope.core.skill.AgentSkill;
import io.agentscope.core.skill.repository.AgentSkillRepository;
import io.agentscope.core.skill.repository.ClasspathSkillRepository;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.IsolationScope;
import io.agentscope.harness.agent.filesystem.spec.LocalFilesystemSpec;
import io.agentscope.harness.agent.memory.MemoryConfig;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerFilesystemSpec;
import io.agentscope.harness.agent.workspace.LocalFsMode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.admin.AdminConfigService;
import org.example.scaffold.admin.CustomRegistryService;
import org.example.scaffold.admin.CustomToolDefinition;
import org.example.scaffold.component.compaction.CompactionConfiguration;
import org.example.scaffold.component.tools.HttpAgentTool;
import org.example.scaffold.properties.AgentProperties;
import org.example.scaffold.properties.CompactionProperties;
import org.example.scaffold.runtime.contract.AgentBuilderExtension;
import org.example.scaffold.runtime.contract.AgentCommand;
import org.example.scaffold.runtime.contract.MiddlewareExtension;
import org.example.scaffold.runtime.contract.ToolExtension;
import org.example.scaffold.workspace.WorkspaceInitializer;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.annotation.AnnotationAwareOrderComparator;
import org.springframework.web.reactive.function.client.WebClient;

/**
 * Agent 工厂：把 AgentScope 2.0.5 的 Builder 基线配置收敛到一处，并通过 Extension 扩展。
 *
 * <p>职责边界：
 * <ul>
 *   <li>负责模型、状态存储、工作区、压缩、记忆、技能、计划模式、文件系统等基础设施基线；</li>
 *   <li>负责准备一次性的工作区初始化（目录 + 模板复制）；</li>
 *   <li>不内置业务工具、业务中间件、业务提示词，这些由 {@link ToolExtension} /
 *       {@link MiddlewareExtension} / {@link AgentBuilderExtension} 提供；</li>
 *   <li>每次 {@link #create(AgentCommand)} 都返回独立的 {@link HarnessAgent}，避免跨 run 共享可变状态。</li>
 * </ul>
 */
@Slf4j
public class AgentFactory {

    private final AgentProperties properties;
    private final CompactionConfiguration compactionConfiguration;
    private final Model agentModel;
    private final AgentStateStore agentStateStore;
    private final ObjectProvider<WorkspaceInitializer> workspaceInitializerProvider;
    private final List<ToolExtension> toolExtensions;
    private final List<MiddlewareExtension> middlewareExtensions;
    private final List<AgentBuilderExtension> builderExtensions;
    private final Path workspace;
    private volatile boolean workspaceReady;
    /** 管理后台运行时覆盖（可选）；为空表示全部使用配置文件默认值。 */
    private volatile AdminConfigService adminConfigService;
    /** 管理后台自定义工具与技能（可选）；为空表示不加载数据库自定义资源。 */
    private volatile CustomRegistryService customRegistryService;
    /** 自定义 HTTP 工具使用的 WebClient 构建器（可选）。 */
    private volatile WebClient.Builder webClientBuilder;
    /** 压缩配置原始属性（可选），用于在管理后台覆盖时派生新的压缩配置。 */
    private volatile CompactionProperties compactionProperties;
    /** 覆盖后的压缩配置缓存，键为「触发条数:保留条数」。 */
    private volatile Map<String, CompactionConfiguration> overrideCompactionCache = Map.of();

    /**
     * 创建 Agent 工厂。
     *
     * @param properties                  Agent 配置
     * @param compactionConfiguration     压缩配置工厂
     * @param agentModel                  可重载模型
     * @param agentStateStore             状态存储（数据库持久化）
     * @param workspaceInitializerProvider 工作区初始化钩子（可选）
     * @param toolExtensions            工具扩展
     * @param middlewareExtensions      中间件扩展
     * @param builderExtensions         Builder 扩展
     */
    public AgentFactory(
            AgentProperties properties,
            CompactionConfiguration compactionConfiguration,
            Model agentModel,
            AgentStateStore agentStateStore,
            ObjectProvider<WorkspaceInitializer> workspaceInitializerProvider,
            List<ToolExtension> toolExtensions,
            List<MiddlewareExtension> middlewareExtensions,
            List<AgentBuilderExtension> builderExtensions) {
        this.properties = properties;
        this.compactionConfiguration = compactionConfiguration;
        this.agentModel = agentModel;
        this.agentStateStore = agentStateStore;
        this.workspaceInitializerProvider = workspaceInitializerProvider;
        this.workspace = properties.getWorkspace().toAbsolutePath().normalize();
        this.toolExtensions = sortedCopy(toolExtensions);
        this.middlewareExtensions = sortedCopy(middlewareExtensions);
        this.builderExtensions = sortedCopy(builderExtensions);
    }

    /**
     * 注入管理后台运行时覆盖服务（可选）。
     *
     * <p>覆盖项在每次 {@link #create(AgentCommand)} 时读取，因此管理页保存后下一次 run 即生效。
     *
     * @param adminConfigService 管理后台配置服务，可为空
     */
    public void setAdminConfigService(AdminConfigService adminConfigService) {
        this.adminConfigService = adminConfigService;
    }

    /**
     * 注入管理后台自定义工具与技能服务（可选）。
     *
     * <p>自定义资源在每次 {@link #create(AgentCommand)} 时读取，因此管理页保存后下一次 run 即生效。
     *
     * @param customRegistryService 自定义资源服务，可为空
     * @param webClientBuilder      自定义 HTTP 工具使用的 WebClient 构建器，可为空
     */
    public void setCustomRegistry(
            CustomRegistryService customRegistryService, WebClient.Builder webClientBuilder) {
        this.customRegistryService = customRegistryService;
        this.webClientBuilder = webClientBuilder;
    }

    /**
     * 注入压缩配置原始属性（可选）：管理后台覆盖触发 / 保留条数时据此派生新的压缩配置。
     *
     * @param compactionProperties 压缩配置属性
     */
    public void setCompactionProperties(CompactionProperties compactionProperties) {
        this.compactionProperties = compactionProperties;
    }

    /**
     * 创建一次执行所需的独立 Agent。
     *
     * <p>该方法不做会话并发控制；同一会话/同一 run 的互斥由 {@code DefaultAgentRuntime} 负责。
     *
     * @param command 执行命令，仅用于日志上下文，不写入 Agent 状态
     * @return 新建的 HarnessAgent
     */
    public HarnessAgent create(AgentCommand command) {
        ensureWorkspace();

        // 每个 Agent 使用独立 Toolkit，避免工具注册互相污染。
        Toolkit toolkit = buildToolkit();

        HarnessAgent.Builder builder = HarnessAgent.builder()
                .name(properties.getName())
                .agentId(properties.getAgentId())
                .description(properties.getDescription())
                .sysPrompt(resolveSystemPrompt())
                .model(agentModel)
                .maxIters(properties.getMaxIters())
                .toolkit(toolkit)
                // 初始权限不在此设置：PermissionAwareAgentStateStore 只对新会话注入默认权限，
                // 已有会话始终以数据库权限表为准，保证权限变更跨重启生效。
                .stateStore(agentStateStore)
                .workspace(workspace)
                .maxContextTokens(properties.getMaxContextTokens());

        applyCompaction(builder);
        applyMemory(builder);
        applySkills(builder);
        applyPlanMode(builder);
        applyFilesystem(builder);

        // 子 Agent 关闭时显式禁用；开启时由 Extension 追加声明。
        if (!properties.isSubagentsEnabled()) {
            builder.disableSubagents();
        }

        // 中间件与 Builder 扩展按 @Order 顺序应用。
        for (MiddlewareExtension extension : middlewareExtensions) {
            var middleware = extension.middleware();
            if (middleware != null) {
                builder.middleware(middleware);
            }
        }
        for (AgentBuilderExtension extension : builderExtensions) {
            extension.extend(builder);
        }

        log.debug("[runtime] 创建 Agent 实例：runId={}，sessionId={}，workspace={}",
                command.runId(), command.sessionId(), workspace);
        return builder.build();
    }

    /** 应用上下文压缩与超大工具结果落盘配置（阈值来自 demo.agent.compaction.*，可被管理后台覆盖）。 */
    private void applyCompaction(HarnessAgent.Builder builder) {
        if (!resolveCompactionEnabled()) {
            return;
        }
        CompactionConfiguration configuration = resolveCompactionConfiguration();
        builder.compaction(configuration.compactionConfig())
                // 超大工具结果落盘到工作区，只向模型回填预览。
                .toolResultEviction(configuration.toolResultEvictionConfig());
    }

    /** 压缩开关：管理后台覆盖优先，否则用配置文件。 */
    private boolean resolveCompactionEnabled() {
        AdminConfigService admin = adminConfigService;
        return admin == null
                ? properties.isCompactionEnabled()
                : admin.compactionEnabled().orElse(properties.isCompactionEnabled());
    }

    /** 管理后台覆盖了触发 / 保留条数时按覆盖值构建压缩配置，并按参数缓存避免每次 run 重建。 */
    private CompactionConfiguration resolveCompactionConfiguration() {
        AdminConfigService admin = adminConfigService;
        CompactionProperties base = compactionProperties;
        if (admin == null || base == null) {
            return compactionConfiguration;
        }
        Optional<Integer> trigger = admin.compactionTriggerMessages();
        Optional<Integer> keep = admin.compactionKeepMessages();
        if (trigger.isEmpty() && keep.isEmpty()) {
            return compactionConfiguration;
        }
        String cacheKey = trigger.orElse(null) + ":" + keep.orElse(null);
        CompactionConfiguration cached = overrideCompactionCache.get(cacheKey);
        if (cached != null) {
            return cached;
        }
        CompactionProperties derived = new CompactionProperties();
        BeanUtils.copyProperties(base, derived);
        trigger.ifPresent(derived::setTriggerMessages);
        keep.ifPresent(derived::setKeepMessages);
        CompactionConfiguration configuration = new CompactionConfiguration(derived);
        Map<String, CompactionConfiguration> next = new HashMap<>(overrideCompactionCache);
        next.put(cacheKey, configuration);
        overrideCompactionCache = Map.copyOf(next);
        return configuration;
    }

    /** 系统提示词：管理后台覆盖优先，否则用配置文件。 */
    private String resolveSystemPrompt() {
        AdminConfigService admin = adminConfigService;
        return admin == null
                ? properties.getSystemPrompt()
                : admin.systemPrompt().orElse(properties.getSystemPrompt());
    }

    /**
     * 构建本次 Agent 独占的工具集。
     *
     * <p>工具来源有两处：项目内置的 {@link ToolExtension}，以及管理页保存在数据库中的自定义 HTTP 工具；
     * 管理后台「工具设置」中被禁用的工具按名称剔除。数据库工具每次 run 重新读取，保存后下一次 run 即生效。
     */
    private Toolkit buildToolkit() {
        AdminConfigService admin = adminConfigService;
        Set<String> disabled = admin == null ? Set.of() : admin.disabledTools();
        Toolkit all = new Toolkit();
        for (ToolExtension extension : toolExtensions) {
            extension.register(all);
        }
        registerCustomTools(all);
        if (disabled.isEmpty()) {
            return all;
        }
        Toolkit toolkit = new Toolkit();
        for (String name : all.getToolNames()) {
            if (disabled.contains(name)) {
                continue;
            }
            AgentTool tool = all.getTool(name);
            if (tool != null) {
                toolkit.registerAgentTool(tool);
            }
        }
        return toolkit;
    }

    /** 把数据库中已启用的自定义 HTTP 工具注册进工具集；单条失败不影响其它工具。 */
    private void registerCustomTools(Toolkit toolkit) {
        CustomRegistryService custom = customRegistryService;
        if (custom == null || webClientBuilder == null) {
            return;
        }
        for (CustomToolDefinition definition : custom.enabledTools()) {
            try {
                toolkit.registerAgentTool(new HttpAgentTool(definition, webClientBuilder.build()));
            } catch (RuntimeException e) {
                log.warn("[tool] 自定义工具注册失败，已跳过：name={}，error={}",
                        definition.name(), e.getClass().getSimpleName());
            }
        }
    }

    /** 应用长期记忆配置。 */
    private void applyMemory(HarnessAgent.Builder builder) {
        if (!properties.isMemoryEnabled()) {
            return;
        }
        builder.memory(MemoryConfig.builder()
                // 每次 call() 结束时触发记忆提炼，但 10 分钟内最多触发一次。
                .flushTrigger(MemoryConfig.FlushTrigger.throttled(Duration.ofMinutes(10)))
                // 整理后 MEMORY.md 的最大 Token 数。
                .consolidationMaxTokens(4000)
                // 两次后台整理的最小间隔。
                .consolidationMinGap(Duration.ofMinutes(30))
                // 每日日志保留 90 天，会话日志保留 180 天。
                .dailyFileRetentionDays(90)
                .sessionRetentionDays(180)
                .build());
    }

    /** 应用技能仓库配置（内置 classpath 技能 + 管理页数据库技能；管理后台可按名称取消挂载）。 */
    private void applySkills(HarnessAgent.Builder builder) {
        if (!properties.isSkillsEnabled()) {
            return;
        }
        try {
            ClasspathSkillRepository repository = new ClasspathSkillRepository("skills");
            AdminConfigService admin = adminConfigService;
            Set<String> disabled = admin == null ? Set.of() : admin.disabledSkills();
            AgentSkillRepository delegate = withDatabaseSkills(repository);
            builder.skillRepository(disabled.isEmpty()
                    ? delegate
                    : new FilteredAgentSkillRepository(delegate, disabled));
        } catch (IOException e) {
            throw new IllegalStateException("加载 classpath 技能仓库失败", e);
        }
    }

    /** 存在已启用的数据库技能时，合并成「内置 + 数据库」仓库（同名以数据库版本为准）。 */
    private AgentSkillRepository withDatabaseSkills(AgentSkillRepository repository) {
        CustomRegistryService custom = customRegistryService;
        if (custom == null) {
            return repository;
        }
        List<AgentSkill> databaseSkills = custom.enabledSkills().stream()
                .map(CustomRegistryService::toAgentSkill)
                .toList();
        if (databaseSkills.isEmpty()) {
            return repository;
        }
        log.debug("[skill] 合并数据库自定义技能：count={}", databaseSkills.size());
        return new DatabaseAwareSkillRepository(repository, databaseSkills);
    }

    /** 应用计划模式与任务清单配置。 */
    private void applyPlanMode(HarnessAgent.Builder builder) {
        if (!properties.isPlanModeEnabled()) {
            return;
        }
        builder.enablePlanMode()
                .planFileDirectory("plans")
                .allowShellInPlanMode(false)
                // 任务清单（todo_write），常与计划模式配合。
                .enableTaskList()
                // meta 工具（如 reset_tools）。
                .enableMetaTool(true);
    }

    /** 应用本地文件系统或 Docker 沙箱配置。 */
    private void applyFilesystem(HarnessAgent.Builder builder) {
        if (properties.isSandboxEnabled()) {
            // Docker 沙箱：所有文件操作与 shell 都在隔离容器内执行，宿主机不受影响。
            // 注意：子类特有方法必须在基类方法 isolationScope(...) 之前调用，否则链式返回类型会丢失。
            builder.filesystem(new DockerFilesystemSpec()
                    .image(properties.getSandboxImage())
                    .memorySizeBytes(512 * 1024 * 1024L)
                    .cpuCount(2L)
                    .workspaceRoot("/workspace")
                    .environment(Map.of("LANG", "C.UTF-8"))
                    .isolationScope(IsolationScope.USER));
            log.info("[filesystem] 模式=docker（镜像={}）", properties.getSandboxImage());
            return;
        }
        // 本地 + shell：上层可写层位于 workspace，下层只读层位于项目目录；
        // ROOTED 模式只允许访问 workspace、project 与额外允许的工作目录，拒绝 .. 穿越。
        builder.filesystem(new LocalFilesystemSpec()
                .project(Path.of("").toAbsolutePath().normalize())
                .mode(LocalFsMode.ROOTED)
                // 不继承父进程全部环境变量，只显式注入需要的变量，降低密钥泄漏风险。
                .inheritEnv(false)
                .env("DEMO_AGENT", properties.getName())
                .executeTimeoutSeconds(60)
                .maxOutputBytes(50_000));
        log.info("[filesystem] 模式=local（workspace={}）", workspace);
    }

    /** 确保工作区只初始化一次；初始化失败直接抛出，避免后续 Agent 在残缺工作区运行。 */
    private void ensureWorkspace() {
        if (workspaceReady) {
            return;
        }
        synchronized (this) {
            if (workspaceReady) {
                return;
            }
            WorkspaceInitializer initializer = workspaceInitializerProvider.getIfAvailable();
            try {
                if (initializer != null) {
                    initializer.initialize(workspace);
                } else {
                    Files.createDirectories(workspace);
                }
            } catch (IOException e) {
                throw new IllegalStateException("工作区初始化失败: " + workspace, e);
            }
            workspaceReady = true;
            log.info("[workspace] 初始化完成：{}", workspace);
        }
    }

    /** 复制并排序 Extension，避免修改 Spring 注入的原始集合。 */
    private static <T> List<T> sortedCopy(List<T> extensions) {
        List<T> copy = new ArrayList<>(extensions);
        AnnotationAwareOrderComparator.sort(copy);
        return List.copyOf(copy);
    }
}
