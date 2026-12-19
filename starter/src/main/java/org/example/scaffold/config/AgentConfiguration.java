package org.example.scaffold.config;

import io.agentscope.core.model.Model;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.skill.repository.ClasspathSkillRepository;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.extensions.model.dashscope.DashScopeChatModel;
import io.agentscope.extensions.model.dashscope.formatter.DashScopeChatFormatter;
import io.agentscope.extensions.model.openai.OpenAIChatModel;
import io.agentscope.extensions.model.openai.formatter.OpenAIChatFormatter;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.IsolationScope;
import io.agentscope.harness.agent.filesystem.spec.LocalFilesystemSpec;
import io.agentscope.harness.agent.memory.MemoryConfig;
import io.agentscope.harness.agent.memory.compaction.CompactionConfig;
import io.agentscope.harness.agent.memory.compaction.ToolResultEvictionConfig;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerFilesystemSpec;
import io.agentscope.harness.agent.subagent.SubagentDeclaration;
import io.agentscope.harness.agent.subagent.WorkspaceMode;
import io.agentscope.harness.agent.workspace.LocalFsMode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.component.middleware.AuditLogMiddleware;
import org.example.scaffold.component.middleware.StopOnAllDeniedMiddleware;
import org.example.scaffold.component.tools.DeleteNoteTool;
import org.example.scaffold.component.tools.WorkspaceTools;
import org.example.scaffold.persistence.config.PersistenceConfiguration;
import org.example.scaffold.properties.AgentProperties;
import org.example.scaffold.properties.ModelProperties;
import org.example.scaffold.workspace.WorkspaceInitializer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Spring 装配中心：把截图要求的全部核心组件与 Harness 能力交给 Spring 容器管理。
 *
 * <p>设计原则（以 AgentScope 2.0.5 官方文档为主，仅用 Spring 做 Bean 管理与配置绑定）：
 * <ul>
 *   <li><b>配置</b>：{@link AgentProperties} 绑定 {@code demo.agent.*}，{@link ModelProperties} 绑定 {@code demo.model.*}；</li>
 *   <li><b>Model</b>：{@link #agentModel} 按 {@link ModelProperties} 显式构建 {@code DashScopeChatModel}；</li>
 *   <li><b>Tool</b>：{@link WorkspaceTools}、{@link DeleteNoteTool} 声明为 Bean，统一注册进 {@link Toolkit}；</li>
 *   <li><b>Middleware</b>：{@link AuditLogMiddleware}、{@link StopOnAllDeniedMiddleware} 声明为 Bean 并挂载；</li>
 *   <li><b>Permission System</b>：{@link PermissionContextState} 默认权限模板由可选 Bean 提供
 *       （演示层见 {@code DemoPermissionConfiguration}），脚手架不内置业务规则；</li>
 *   <li><b>上下文与 AgentState</b>：{@link AgentStateStore} Bean（数据库持久化，见 {@link PersistenceConfiguration}）；</li>
 *   <li><b>Harness 能力</b>：在 {@link #harnessAgent} 中按官方 Builder API 逐项配置工作区、上下文压缩、
 *       超大工具结果落盘、记忆、文件系统 / 沙箱、子 Agent、技能、计划模式。</li>
 * </ul>
 *
 * <p>当 {@code demo.model.api-key} 未配置时，{@code agentModel} 与 {@code harnessAgent}
 * 两个 Bean 不会创建（条件装配），应用仍能正常启动并打印离线组件说明。
 */
@Slf4j
@Configuration
public class AgentConfiguration {

    /**
     * 模型 Bean：按 {@code demo.model.provider} 选择对应厂商的 ChatModel Builder 创建模型。
     *
     * <p>支持的 provider：
     * <ul>
     *   <li>{@code dashscope}（默认）：阿里云百炼，{@link DashScopeChatModel}，如 {@code qwen-plus}；</li>
     *   <li>{@code openai}：OpenAI 官方及所有 OpenAI 兼容接口（DeepSeek、内部网关、vLLM 等），
     *       使用 {@link OpenAIChatModel}，{@code base-url} 指向兼容端点即可。</li>
     * </ul>
     *
     * <p>API Key、模型名、端点、是否流式等全部来自 Spring 属性 {@link ModelProperties}
     * （前缀 {@code demo.model}）。仅当 {@code demo.model.api-key} 非空时注册。
     */
    @Bean
    @ConditionalOnExpression("'${demo.model.api-key:}'.trim().length() > 0")
    public Model agentModel(ModelProperties model) {
        String provider = model.getProvider() == null || model.getProvider().isBlank()
                ? "dashscope"
                : model.getProvider().trim().toLowerCase();
        String baseUrl = model.getBaseUrl() == null || model.getBaseUrl().isBlank()
                ? null
                : model.getBaseUrl().trim();
        return switch (provider) {
            case "dashscope" -> {
                DashScopeChatModel.Builder builder = DashScopeChatModel.builder()
                        .apiKey(model.getApiKey())
                        .modelName(model.getModelName())
                        .stream(model.isStream())
                        .formatter(new DashScopeChatFormatter());
                if (baseUrl != null) {
                    builder.baseUrl(baseUrl);
                }
                yield builder.build();
            }
            case "openai" -> {
                // OpenAI 兼容接口（OpenAI 官方 / DeepSeek / 企业内网网关 / vLLM 等）：
                // base-url 必填（例如 https://api.openai.com/v1 或内部网关地址），
                // endpointPath 使用扩展默认值（/chat/completions）。
                if (baseUrl == null) {
                    throw new IllegalArgumentException(
                            "provider=openai 时必须配置 demo.model.base-url（例如 https://api.openai.com/v1）");
                }
                OpenAIChatModel.Builder builder = OpenAIChatModel.builder()
                        .apiKey(model.getApiKey())
                        .baseUrl(baseUrl)
                        .modelName(model.getModelName())
                        .stream(model.isStream())
                        .formatter(new OpenAIChatFormatter());
                yield builder.build();
            }
            // 后续接入 Gemini / Anthropic / Ollama 时，在此增加对应 case 并引入扩展依赖即可。
            default -> throw new IllegalArgumentException(
                    "不支持的模型提供方: " + provider + "（当前示例支持: dashscope、openai）");
        };
    }

    /**
     * 自定义工具（注解式）：依赖、时区、计算器、保存笔记。
     */
    @Bean
    public WorkspaceTools workspaceTools(AgentProperties properties) {
        Path notesRoot = properties.getWorkspace().toAbsolutePath().normalize().resolve("notes");
        return new WorkspaceTools(notesRoot);
    }

    /**
     * 自定义工具（继承 ToolBase 式）：删除笔记，带工具内置权限检查。
     */
    @Bean
    public DeleteNoteTool deleteNoteTool(AgentProperties properties) {
        Path notesRoot = properties.getWorkspace().toAbsolutePath().normalize().resolve("notes");
        return new DeleteNoteTool(notesRoot);
    }

    /**
     * 中间件：覆盖 5 个钩子的结构化审计日志与耗时统计。
     */
    @Bean
    public AuditLogMiddleware auditLogMiddleware() {
        return new AuditLogMiddleware();
    }

    /**
     * 中间件：本轮所有工具调用被用户拒绝时，立即终止 Agent 循环。
     */
    @Bean
    public StopOnAllDeniedMiddleware stopOnAllDeniedMiddleware() {
        return new StopOnAllDeniedMiddleware();
    }

    /**
     * 核心 Bean：按官方 2.0.5 {@code HarnessAgent.builder()} 装配完整 Agent。
     *
     * <p>依赖注入说明：参数中的各 Bean 均由 Spring 管理。工作区准备通过可选的
     * {@link WorkspaceInitializer} 钩子完成：演示环境由 {@code DemoWorkspaceInitializer} 复制示例模板；
     * 生产环境通常已提前准备完备，未提供该 Bean 时仅确保工作区目录存在。
     * {@code destroyMethod = "close"} 让容器关闭时释放 Agent 资源。
     */
    @Bean(destroyMethod = "close")
    @ConditionalOnExpression("'${demo.model.api-key:}'.trim().length() > 0")
    public HarnessAgent harnessAgent(
            AgentProperties properties,
            Model agentModel,
            AgentStateStore agentStateStore,
            ObjectProvider<WorkspaceInitializer> workspaceInitializerProvider,
            WorkspaceTools workspaceTools,
            DeleteNoteTool deleteNoteTool,
            AuditLogMiddleware auditLogMiddleware,
            StopOnAllDeniedMiddleware stopOnAllDeniedMiddleware)
            throws IOException {

        Path workspace = properties.getWorkspace().toAbsolutePath().normalize();
        WorkspaceInitializer workspaceInitializer = workspaceInitializerProvider.getIfAvailable();
        if (workspaceInitializer != null) {
            workspaceInitializer.initialize(workspace);
        } else {
            Files.createDirectories(workspace);
        }
        Path projectDir = Path.of("").toAbsolutePath().normalize();

        // ===== Tool：注册自定义工具（Harness 内置工具由框架自动追加到同一个 Toolkit）=====
        /**
         * 如果对象 instanceof AgentTool（例如 DeleteNoteTool 继承 ToolBase），就直接把它当作一个工具注册，不做反射扫描。
         * 否则对 object.getClass().getDeclaredMethods() 遍历：
         * 找出带 @Tool 的方法；
         * 对每个方法调用 registerToolMethod → ReflectiveFunctionTool.create(...)；
         * 在 ReflectiveFunctionTool.create 中立即调用 ToolSchemaGenerator.generateParameterSchema(method, injectedParamNames, strict)，通过反射解析方法签名、@ToolParam 和参数类型，生成 JSON Schema，并存入这个 ReflectiveFunctionTool（它本质上是 ToolBase 子类）中。
         */
        Toolkit toolkit = new Toolkit();
        toolkit.registerTool(workspaceTools);
        toolkit.registerTool(deleteNoteTool);

        // ===== 基础 Builder：身份 / 模型 / 工具 / 中间件 / 权限 / 状态 / 工作区 =====
        HarnessAgent.Builder builder = HarnessAgent.builder()
                .name(properties.getName())
                .agentId(properties.getAgentId())
                .description(properties.getDescription())
                .sysPrompt(properties.getSystemPrompt())
                .model(agentModel)
                .maxIters(properties.getMaxIters())
                .toolkit(toolkit)
                .middleware(auditLogMiddleware)
                .middleware(stopOnAllDeniedMiddleware)
                // 注意：这里不直接设置 builder.permissionContext(...)。
                // AgentScope 首次加载会话时会用 builder 中的初始权限覆盖数据库里已持久化的权限，
                // 初始权限改由 PermissionAwareAgentStateStore 仅在“新会话”时注入，
                // 已有会话始终以数据库权限表为准，保证权限模式与规则跨重启生效。
                .stateStore(agentStateStore)
                .workspace(workspace)
                .maxContextTokens(properties.getMaxContextTokens());

        // ===== Harness：上下文压缩 =====
        if (properties.isCompactionEnabled()) {
            builder.compaction(CompactionConfig.builder()
                            // 消息数达到 30 条触发摘要压缩，保留最近 10 条原文。
                            .triggerMessages(30)
                            .keepMessages(10)
                            // 压缩前对超长工具参数做非 LLM 截断，降低摘要成本。
                            .truncateArgs(CompactionConfig.TruncateArgsConfig.builder()
                                    .maxArgLength(2000)
                                    .truncationText("... [已截断] ...")
                                    .build())
                            // 压缩前把前缀中的新事实写入每日记忆日志。
                            .flushBeforeCompact(true)
                            // 压缩前把原始消息追加到未压缩的 *.log.jsonl，供回溯。
                            .offloadBeforeCompact(true)
                            .build())
                    // 超大工具结果落盘到工作区，只向模型回填预览。
                    .toolResultEviction(ToolResultEvictionConfig.defaults());
        }

        // ===== Harness：长期记忆 =====
        if (properties.isMemoryEnabled()) {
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

        // ===== Harness：技能 =====
        // 来源 1：工作区 workspace/skills/weekly-report/SKILL.md（自动发现）；
        // 来源 2：classpath 资源 skills/ 下的技能包（随 JAR 分发）。
        if (properties.isSkillsEnabled()) {
            builder.skillRepository(new ClasspathSkillRepository("skills"));
        }

        // ===== Harness：子 Agent =====
        // 来源 1：工作区 workspace/subagents/researcher.md（自动发现）；
        // 来源 2：代码声明的 reviewer 子 Agent（共享工作区、最多 6 步、只读工具、持久化会话）。
        if (properties.isSubagentsEnabled()) {
            builder.subagent(SubagentDeclaration.builder()
                    .name("reviewer")
                    .description("文档与代码审阅子 Agent：对指定文件或内容做独立审阅，输出问题清单与改进建议。")
                    .inlineAgentsBody("""
                            你是一个审阅子 Agent。
                            1. 使用 read_file / grep_files / list_files 收集必要上下文；
                            2. 从正确性、可读性、风险三个维度列出问题，指明文件与原因；
                            3. 最后给出整体评价（1-5 分）和不超过 3 条优先改进建议。
                            不要修改任何文件，信息不足时如实说明。
                            """)
                    .workspaceMode(WorkspaceMode.SHARED)
                    .steps(6)
                    .persistSession(true)
                    .tools(List.of("read_file", "grep_files", "list_files"))
                    .build());
        }

        // ===== Harness：计划模式 =====
        if (properties.isPlanModeEnabled()) {
            builder.enablePlanMode()
                    .planFileDirectory("plans")
                    .allowShellInPlanMode(false)
                    // 任务清单（todo_write），常与计划模式配合。
                    .enableTaskList()
                    // meta 工具（如 reset_tools）。
                    .enableMetaTool(true);
        }

        // ===== Harness：文件系统 / 沙箱 =====
        if (properties.isSandboxEnabled()) {
            // Docker 沙箱：所有文件操作与 shell 都在隔离容器内执行，宿主机不受影响。
            // 注意：子类特有方法（image / memorySizeBytes / cpuCount / workspaceRoot / environment）
            // 必须在基类方法 isolationScope(...) 之前调用，否则链式返回类型会丢失。
            builder.filesystem(new DockerFilesystemSpec()
                    .image(properties.getSandboxImage())
                    .memorySizeBytes(512 * 1024 * 1024L)
                    .cpuCount(2L)
                    .workspaceRoot("/workspace")
                    .environment(Map.of("LANG", "C.UTF-8"))
                    .isolationScope(IsolationScope.USER));
            log.info("[filesystem] 模式=docker（镜像={}）", properties.getSandboxImage());
        } else {
            // 本地 + shell：上层可写层位于 workspace，下层只读层位于项目目录；
            // ROOTED 模式只允许访问 workspace、project 与额外允许的工作目录，拒绝 .. 穿越。
            builder.filesystem(new LocalFilesystemSpec()
                    .project(projectDir)
                    .mode(LocalFsMode.ROOTED)
                    // 不继承父进程全部环境变量，只显式注入需要的变量，降低密钥泄漏风险。
                    .inheritEnv(false)
                    .env("DEMO_AGENT", properties.getName())
                    .executeTimeoutSeconds(60)
                    .maxOutputBytes(50_000));
            log.info("[filesystem] 模式=local（workspace={}）", workspace);
        }

        return builder.build();
    }
}
