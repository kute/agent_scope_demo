package org.example.scaffold.runtime;

import io.agentscope.core.model.Model;
import io.agentscope.core.skill.repository.ClasspathSkillRepository;
import io.agentscope.core.state.AgentStateStore;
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
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.component.compaction.CompactionConfiguration;
import org.example.scaffold.properties.AgentProperties;
import org.example.scaffold.runtime.contract.AgentBuilderExtension;
import org.example.scaffold.runtime.contract.AgentCommand;
import org.example.scaffold.runtime.contract.MiddlewareExtension;
import org.example.scaffold.runtime.contract.ToolExtension;
import org.example.scaffold.workspace.WorkspaceInitializer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.annotation.AnnotationAwareOrderComparator;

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
        Toolkit toolkit = new Toolkit();
        for (ToolExtension extension : toolExtensions) {
            extension.register(toolkit);
        }

        HarnessAgent.Builder builder = HarnessAgent.builder()
                .name(properties.getName())
                .agentId(properties.getAgentId())
                .description(properties.getDescription())
                .sysPrompt(properties.getSystemPrompt())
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

    /** 应用上下文压缩与超大工具结果落盘配置（阈值来自 demo.agent.compaction.*）。 */
    private void applyCompaction(HarnessAgent.Builder builder) {
        if (!properties.isCompactionEnabled()) {
            return;
        }
        builder.compaction(compactionConfiguration.compactionConfig())
                // 超大工具结果落盘到工作区，只向模型回填预览。
                .toolResultEviction(compactionConfiguration.toolResultEvictionConfig());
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

    /** 应用技能仓库配置（工作区 skills/ 由 Harness 自动发现）。 */
    private void applySkills(HarnessAgent.Builder builder) {
        if (!properties.isSkillsEnabled()) {
            return;
        }
        try {
            builder.skillRepository(new ClasspathSkillRepository("skills"));
        } catch (IOException e) {
            throw new IllegalStateException("加载 classpath 技能仓库失败", e);
        }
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
