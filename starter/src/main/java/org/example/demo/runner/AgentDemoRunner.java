package org.example.demo.runner;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.RequireUserConfirmEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.message.UserMessage;
import io.agentscope.core.permission.PermissionMode;
import io.agentscope.core.state.AgentState;
import io.agentscope.harness.agent.HarnessAgent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Scanner;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.example.demo.channel.ChannelDemo;
import org.example.scaffold.common.logging.LogContext;
import org.example.scaffold.common.logging.ReactorLogContext;
import org.example.scaffold.component.EventPrinter;
import org.example.scaffold.model.config.ModelConfig;
import org.example.scaffold.model.service.ModelConfigService;
import org.example.scaffold.observability.TraceIds;
import org.example.scaffold.properties.AgentProperties;
import org.example.scaffold.runtime.contract.RuntimeContextKeys;
import org.example.demo.init.DemoPermissionPolicy;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 演示运行器（Spring 的 {@code ApplicationRunner}）：容器启动完成后自动执行。
 *
 * <p><b>默认关闭</b>：只有显式配置 {@code demo.runner.enabled=true}（或环境变量
 * {@code DEMO_RUNNER_ENABLED=true}、命令行参数 {@code --demo.runner.enabled=true}）时才会注册本 Bean，
 * 并在服务启动后执行演示；关闭时容器中不存在本 Bean，应用仅提供 HTTP API、聊天页面与 Worker 链路，
 * 不会在启动后自动调用模型。演示专用的 {@code HarnessAgent} Bean（{@code DemoAgentConfiguration}）
 * 使用同一开关，避免关闭时额外创建长驻 Agent。
 *
 * <p>覆盖截图要求的全部内容：
 * <ul>
 *   <li><b>核心组件</b>：智能体、消息与事件、Middleware、Model、Permission System、Tool、上下文与 AgentState；</li>
 *   <li><b>Harness 能力</b>：Harness 架构、上下文压缩、工作区、记忆、文件系统、沙箱、子 Agent、
 *       技能、计划模式、Channel。</li>
 * </ul>
 *
 * <p>运行参数（仅在开启后生效）：
 * <ul>
 *   <li>{@code --chat}：进入交互对话模式（默认执行引导式自动演示）；</li>
 *   <li>{@code --demo.agent.sandbox-enabled=true}：切换为 Docker 沙箱文件系统；</li>
 *   <li>{@code --demo.agent.workspace=...} 等任意 {@code demo.agent.*} 均可通过命令行/环境变量覆盖。</li>
 * </ul>
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "demo.runner", name = "enabled", havingValue = "true")
public class AgentDemoRunner implements ApplicationRunner {

    /** Agent 配置（由 application.yml 的 demo.agent.* 绑定）。 */
    private final AgentProperties properties;
    /** 模型配置服务：数据库优先、demo.model.* 兜底，支持运行期热刷新。 */
    private final ModelConfigService modelConfigService;
    /** HarnessAgent 单例 Bean（模型未配置时仍会创建，Runner 通过 hasActiveModel 判断离线模式）。 */
    private final HarnessAgent agent;
    /** Channel 演示组件。 */
    private final ChannelDemo channelDemo;

    public AgentDemoRunner(
            AgentProperties properties,
            ModelConfigService modelConfigService,
            HarnessAgent agent,
            ChannelDemo channelDemo) {
        this.properties = properties;
        this.modelConfigService = modelConfigService;
        this.agent = agent;
        this.channelDemo = channelDemo;
        // 确保 Reactor 异步线程可从 Context 同步链路字段到 MDC（幂等）。
        ReactorLogContext.install();
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        log.info("============================================================");
        log.info(" AgentScope Java 2.0.5 基础 Agent 演示（Spring Boot）");
        log.info("============================================================");

        // ApplicationArguments 由 Spring Boot 解析命令行参数：--chat 存在即切换交互对话模式，
        // 用于验证同一个 Agent 装配既能自动跑完整演示，也能接收终端输入。
        boolean chatMode = args.containsOption("chat");

        // 1. 判断模型是否已激活：数据库 agentscope_model_config 无启用配置且 demo.model.api-key 为空时，
        //    ModelConfigService 会在启动时标记为离线，Runner 打印离线说明（不调用模型）。
        if (!modelConfigService.hasActiveModel()) {
            try (LogContext.Scope ignored = openTraceScope(newTraceId(), "demo-user", "")) {
                printOfflineGuide();
            }
            return;
        }

        // 2. 打印装配概览：只读调用 HarnessAgent / WorkspaceManager / Toolkit 等 getter，
        // 验证 Spring 装配后的各组件与 application.yml 配置一致（不消耗模型调用）。
        String overviewTraceId = newTraceId();
        try (LogContext.Scope ignored = openTraceScope(overviewTraceId, "demo-user", "")) {
            printAgentOverview(agent);
        }

        // 3. 根据启动参数选择交互对话或引导式自动演示；两条路径都会实际调用 AgentScope 方法。
        try {
            if (chatMode) {
                runInteractiveChat(agent);
            } else {
                runGuidedDemo(agent);
            }
        } finally {
            // 单例 Bean 的 close() 由 Spring 在容器关闭时调用；这里不手动关闭。
            log.info("\n演示结束。");
        }
    }

    // ==================================================================================
    // 演示一：Agent 概览
    // ==================================================================================

    private void printAgentOverview(HarnessAgent agent) {
        ModelConfig activeModel = modelConfigService.currentConfig()
                .orElseThrow(() -> new IllegalStateException("模型未激活，无法打印模型概览"));
        log.info("\n========== 概览：Agent 组件与 Harness 能力 ==========");
        // 验证点：getName / getAgentId / getMaxIters 读取 Agent 配置结果（名称、ID、最大 ReAct 迭代轮数）。
        log.info("Agent 名称          : {}", agent.getName());
        log.info("Agent ID            : {}", agent.getAgentId());
        // 验证点：模型配置来源可能是数据库 agentscope_model_config（字段为空时继承 demo.model.*）
        // 或 Spring 配置 demo.model.* 兜底；API Key 仅展示脱敏摘要。
        log.info("模型                : {} / {}（来源：{}，base-url={}，apiKey={}）",
                activeModel.provider(),
                activeModel.modelName(),
                activeModel.source() == ModelConfig.Source.DATABASE
                        ? "数据库 agentscope_model_config"
                        : "Spring 配置 demo.model.*",
                activeModel.baseUrl() == null ? "(默认)" : activeModel.baseUrl(),
                activeModel.maskedApiKey());
        log.info("最大迭代轮数        : {}", agent.getMaxIters());
        // 验证点：getWorkspaceManager().getWorkspace() 返回 Harness 的工作区根目录；
        // getWorkspaceManager().getFilesystem() 返回当前文件系统实现（Local / Docker 沙箱）。
        log.info("工作区目录          : {}", agent.getWorkspaceManager().getWorkspace());
        // 验证点：getStateStore() 应是 PersistenceConfiguration 装配的装饰器链
        // （PermissionAwareAgentStateStore -> TrimmingAgentStateStore -> JdbcAgentStateStore），而非内存存储。
        log.info("状态存储            : {}（数据库持久化：agentscope_sessions + agentscope_permission_state）",
                agent.getStateStore().getClass().getSimpleName());
        log.info("文件系统实现        : {}",
                agent.getWorkspaceManager().getFilesystem().getClass().getSimpleName());
        log.info("已注册中间件        : AuditLogMiddleware(order=100) + StopOnAllDeniedMiddleware");
        // 以下配置项读取 Spring 绑定的 AgentProperties，验证 demo.agent.* 各能力开关已生效。
        log.info("上下文压缩          : enabled={}（triggerMessages=30, keepMessages=10, ToolResultEvictionConfig.defaults()）",
                properties.isCompactionEnabled());
        log.info("长期记忆            : enabled={}（memory/YYYY-MM-DD.md 日志 + MEMORY.md 长期记忆）",
                properties.isMemoryEnabled());
        log.info("技能仓库            : workspace/skills/weekly-report{}",
                properties.isSkillsEnabled() ? " + classpath:skills/code-explainer" : "");
        log.info("子 Agent            : workspace/subagents/researcher.md + 内置 general-purpose{}",
                properties.isSubagentsEnabled() ? " + 代码声明的 reviewer" : "");
        log.info("计划模式            : enabled={}（plan_enter / plan_write / plan_exit，计划目录 plans/）",
                properties.isPlanModeEnabled());
        // 验证点：stateOf 通过 Agent 委托读取 (user, session) 的 AgentState，这里取新会话的默认权限上下文，
        // 观察 DemoPermissionPolicy 是否把 ALLOW / ASK 规则注入到权限模板中。
        log.info("权限模式（初始）    : {}",
                DemoPermissionPolicy.describe(
                                stateOf(agent, "demo-user", "demo-session-1").getPermissionContext())
                        .replace("\n", " | "));
        // 验证点：getToolkit().getToolNames() 列出注册到 Toolkit 的全部工具（自定义工具 + Harness 内置工具）。
        log.info("Toolkit 全部工具    : {}", agent.getToolkit().getToolNames());

        // 消息与事件的构造示例（不需要调用模型即可验证 Msg / ContentBlock / AgentEvent 的概念区别）。
        printMessageDemo();

        // 展示工作区文件清单（前两层深度）：验证工作区模板确实已复制到 WorkspaceManager 指向的目录。
        log.info("\n[workspace] 工作区文件清单:");
        try (Stream<Path> stream = Files.walk(agent.getWorkspaceManager().getWorkspace(), 3)) {
            stream.filter(Files::isRegularFile)
                    .sorted()
                    .forEach(p -> log.info("  - {}",
                            agent.getWorkspaceManager().getWorkspace().relativize(p)));
        } catch (Exception e) {
            log.warn("  (读取工作区文件清单失败: {})", e.getMessage());
        }
    }

    /** 消息（Msg / ContentBlock）与事件（AgentEvent）的最小构造示例。 */
    private void printMessageDemo() {
        // 验证点：new UserMessage(text) 是官方提供的用户消息便捷构造（内部 role=USER + 一个 TextBlock），
        // 这类 Msg 会进入会话上下文；与下面流式事件不同，Msg 是模型实际消费的对话内容载体。
        Msg userMsg = new UserMessage("你好，请介绍一下你自己。");
        // 验证点：Msg.builder() 按 ContentBlock 构造多模态消息；这里组装一条 ASSISTANT 文本消息。
        Msg assistantMsg = Msg.builder()
                .role(MsgRole.ASSISTANT)
                // 一个 Msg 可包含多个 ContentBlock（文本、图片、工具调用、工具结果、思考等），
                // TextBlock.builder().text(...).build() 构造文本内容块。
                .content(TextBlock.builder().text("我是基于 AgentScope Java 2.0.5 的演示助手。").build())
                .build();
        // 验证点：getRole() 读取消息角色，getTextContent() 提取所有文本块拼接后的正文。
        log.info("[消息示例] user.role={}, user.text={}",
                userMsg.getRole(), userMsg.getTextContent());
        // 验证点：getContent() 返回 ContentBlock 列表，可统计内容块数量（这里应为 1 个 TextBlock）。
        log.info("[消息示例] assistant.role={}, blocks={}, text={}",
                assistantMsg.getRole(), assistantMsg.getContent().size(), assistantMsg.getTextContent());
        // 说明 AgentEvent（流式过程信号，不进入上下文）与 Msg（对话消息）的区别，
        // 后续 streamWithHitl 会通过 agent.streamEvents(...) 实际接收这些事件。
        log.info("[事件说明] 流式过程通过 AgentEvent 表达："
                + "AGENT_START / TEXT_BLOCK_DELTA / TOOL_CALL_START / TOOL_RESULT_END / "
                + "REQUIRE_USER_CONFIRM / REQUEST_STOP / AGENT_END 等");
    }

    // ==================================================================================
    // 演示二：引导式完整演示
    // ==================================================================================

    private void runGuidedDemo(HarnessAgent agent) {
        String userId = "demo-user";
        String sessionId = "demo-session-1";
        // 每个演示段落视为一个独立测试：各自生成独立 traceId，写入 MDC 与 RuntimeContext，
        // 日志中通过 traceId 即可区分不同演示段落的输出。

        // ---------- 1. 基础 ReAct 循环：工具调用 + 流式事件 + 中间件 ----------
        // 验证内容：agent.streamEvents 驱动完整 ReAct 循环——模型推理 -> 调用 calculate / get_current_time ->
        // 工具结果回填 -> 模型总结；第一轮 verbose=true 展示工具开始/结束等事件，中间件观察推理/行动耗时。
        String traceId1 = newTraceId();
        try (LogContext.Scope ignored = openTraceScope(traceId1, userId, sessionId)) {
            // 验证点：RuntimeContext.builder() 构造单次/会话调用上下文，userId + sessionId 决定 AgentState 的隔离键；
            // put(...) 可携带业务自定义属性，中间件和工具可从 RuntimeContext 读取（不持久化为对话消息）。
            RuntimeContext ctx1 = RuntimeContext.builder()
                    .userId(userId)
                    .sessionId(sessionId)
                    .put(RuntimeContextKeys.TRACE_ID, traceId1)
                    .put("demo.scene", "guided-demo")
                    .build();
            log.info("\n========== 演示 1：ReAct 循环 / 工具 / 中间件 / 消息与事件 ==========");
            String prompt1 = "请完成两件小事：1) 调用 calculate 计算 (12+8)*3/5；"
                    + "2) 调用 get_current_time 查询 Asia/Shanghai 当前时间。最后用一句话总结。";
            streamWithHitl(agent, prompt1, ctx1, () -> true, true);
        }

        // ---------- 2. 权限系统 + HITL 人工确认 ----------
        // 验证内容：save_note 命中 ALLOW 规则直接执行并落笔记文件；delete_note 命中 ASK 规则触发 HITL，
        // streamWithHitl 收集 RequireUserConfirmEvent、构造 ConfirmResult 后恢复执行（此处 approver 固定同意，
        // 交互模式下会改为询问 y/n），用于验证规则决策 + 工具内置 checkPermissions + 人工确认闭环。
        String traceId2 = newTraceId();
        try (LogContext.Scope ignored = openTraceScope(traceId2, userId, sessionId)) {
            RuntimeContext ctx2 = RuntimeContext.builder()
                    .userId(userId)
                    .sessionId(sessionId)
                    .put(RuntimeContextKeys.TRACE_ID, traceId2)
                    .put("demo.scene", "guided-demo")
                    .build();
            log.info("\n========== 演示 2：Permission System + HITL 人工确认 ==========");
            String prompt2 = "请依次做两件事：1) 调用 save_note，标题为 meeting，内容为“周会纪要：周四下午三点”；"
                    + "2) 调用 delete_note 删除路径 demo-user/meeting.md。";
            streamWithHitl(agent, prompt2, ctx2, () -> true, true);
        }

        // ---------- 3. 上下文与 AgentState：跨轮次持久化 + 会话隔离 ----------
        // 验证内容：stateOf 经 Agent 委托读取 (userId, sessionId) 的 AgentState；
        // getContext().size() 反映跨轮次累积的上下文消息数，getSummary() 可观察压缩摘要。
        String traceId3 = newTraceId();
        try (LogContext.Scope ignored = openTraceScope(traceId3, userId, sessionId)) {
            log.info("\n========== 演示 3：上下文与 AgentState（持久化 + 会话隔离） ==========");
            AgentState state = stateOf(agent, userId, sessionId);
            log.info("[state] 会话 {} 当前上下文消息数={}, summary={}",
                    sessionId, state.getContext().size(),
                    state.getSummary() == null ? "(无)" : state.getSummary());

            // 验证内容：同一会话继续提问，Agent 应能根据上轮工具调用与回答回忆已保存的笔记标题（上下文跨轮保持）。
            RuntimeContext ctx3 = RuntimeContext.builder()
                    .userId(userId)
                    .sessionId(sessionId)
                    .put(RuntimeContextKeys.TRACE_ID, traceId3)
                    .build();
            String prompt3 = "不调用工具，仅根据我们当前的对话回答：刚才让你保存的笔记标题是什么？";
            streamWithHitl(agent, prompt3, ctx3, () -> true, false);

            // 新会话：换 sessionId 构造独立 RuntimeContext，验证会话隔离——新会话上下文为空，不应知道上个会话的笔记标题。
            RuntimeContext otherSession = RuntimeContext.builder()
                    .userId(userId)
                    .sessionId("demo-session-2")
                    .put(RuntimeContextKeys.TRACE_ID, traceId3)
                    .build();
            // 验证点：调用 agent.getDelegate().getAgentState(...) 读取新会话，上下文消息数应为 0。
            log.info("\n[state] 新会话 demo-session-2 的上下文消息数={}（应为 0，实现会话隔离）",
                    stateOf(agent, userId, "demo-session-2").getContext().size());
            String prompt4 = "不调用工具，仅回答：你知道我刚才保存的笔记标题吗？不知道请直接说不知道。";
            streamWithHitl(agent, prompt4, otherSession, () -> true, false);
        }

        // ---------- 4. Plan Mode：程序化进入 / 退出 + 对话中写计划 ----------
        // 验证内容：通过 HarnessAgent 的 Plan Mode API 程序化切换计划模式，并在 isPlanModeActive 中观察状态变化。
        String traceId4 = newTraceId();
        try (LogContext.Scope ignored = openTraceScope(traceId4, userId, "plan-session")) {
            log.info("\n========== 演示 4：Plan Mode 计划模式 ==========");
            RuntimeContext planCtx = RuntimeContext.builder()
                    .userId(userId)
                    .sessionId("plan-session")
                    .put(RuntimeContextKeys.TRACE_ID, traceId4)
                    .build();
            // 验证点：新会话初始 isPlanModeActive=false；enterPlanMode/exitPlanMode 是程序化开关，
            // 实际会更新该会话的 AgentState.planModeContext，可直接生效而不经过 HITL。
            log.info("[plan] 进入前 isPlanModeActive={}", agent.isPlanModeActive(planCtx));
            agent.enterPlanMode(planCtx);
            log.info("[plan] 已进入计划模式（只读阶段）isPlanModeActive={}", agent.isPlanModeActive(planCtx));
            agent.exitPlanMode(planCtx);
            log.info("[plan] 程序化退出后 isPlanModeActive={}（程序化退出不触发 HITL；模型调用 plan_exit 时才需要用户确认）",
                    agent.isPlanModeActive(planCtx));

            // 验证内容：让模型自行调用 plan_enter 进入计划模式，再用 plan_write 写入 plans/PLAN.md，
            // 检查 AgentState 中计划模式仍处于激活状态且工作区生成了计划文件。
            log.info("\n[plan] 让模型在对话中演示 Plan Mode（进入 -> plan_write 写 plans/PLAN.md）：");
            String planPrompt = "请进入计划模式（调用 plan_enter），把我的需求“整理本项目的组件说明文档”写成一份简短计划"
                    + "（调用 plan_write 写入 plans/PLAN.md），先不要退出计划模式。";
            streamWithHitl(agent, planPrompt, planCtx, () -> true, false);
            // 验证点：isPlanModeActive 读取当前会话计划模式状态；Files.exists 检查 plan_write 工具是否真的写入文件。
            log.info("[plan] 计划模式状态={}，plans/PLAN.md 是否存在={}",
                    agent.isPlanModeActive(planCtx),
                    Files.exists(agent.getWorkspaceManager().getWorkspace().resolve("plans/PLAN.md")));
        }

        // ---------- 5. Channel：会话路由 + 每用户独立会话 ----------
        // 验证内容：委托 ChannelDemo 走 ChatUiChannel/Gateway 路径，验证会话路由、同步发送与流式事件投递；
        // 这里用 EventPrinter 作为事件消费者，把 AgentEvent 打印出来。
        String traceId5 = newTraceId();
        try (LogContext.Scope ignored = openTraceScope(traceId5, userId, sessionId)) {
            EventPrinter channelPrinter = new EventPrinter();
            channelDemo.run(agent, event -> channelPrinter.onEvent(event, false));
        }
    }

    // ==================================================================================
    // 演示三：交互式对话
    // ==================================================================================

    private void runInteractiveChat(HarnessAgent agent) {
        String userId = "cli-user";
        String sessionId = "cli-session";
        // 验证点：交互模式同样通过 RuntimeContext 绑定用户与会话；后续 /state、/clear、/plan、/perm
        // 都围绕这一个 (userId, sessionId) 会话操作，验证运行期会话状态管理与持久化。
        RuntimeContext ctx = RuntimeContext.builder().userId(userId).sessionId(sessionId).build();

        Scanner scanner = new Scanner(System.in);
        log.info("\n========== 交互对话模式 ==========");
        log.info("直接输入内容即可与 Agent 对话；支持命令：");
        log.info("  /state            查看当前会话 AgentState 摘要");
        log.info("  /plan on|off      程序化进入/退出计划模式");
        log.info("  /perm <MODE>      切换权限模式，如 DEFAULT / ACCEPT_EDITS / EXPLORE / BYPASS / DONT_ASK");
        log.info("  /clear            清空当前会话上下文");
        log.info("  /exit             退出");

        while (true) {
            log.info("\n你> ");
            if (!scanner.hasNextLine()) {
                break;
            }
            String line = scanner.nextLine().trim();
            if (line.isEmpty()) {
                continue;
            }
            if ("/exit".equalsIgnoreCase(line) || "/quit".equalsIgnoreCase(line)) {
                break;
            }
            if ("/state".equals(line)) {
                // 验证点：通过 stateOf（委托 getAgentState）读取持久化的上下文/摘要，
                // 再调用 getPermissionMode / isPlanModeActive 核对当前会话的权限模式与计划模式状态。
                AgentState st = stateOf(agent, userId, sessionId);
                log.info("[state] context 消息数={}, summary={}, permissionMode={}, planMode={}",
                        st.getContext().size(), st.getSummary(),
                        agent.getPermissionMode(userId, sessionId), agent.isPlanModeActive(ctx));
                continue;
            }
            if ("/clear".equals(line)) {
                // 验证点：clearContext(ctx) 清空当前会话上下文并触发状态持久化更新，后续提问不再带历史消息。
                agent.clearContext(ctx);
                log.info("[state] 已清空当前会话上下文。");
                continue;
            }
            if (line.startsWith("/plan")) {
                String arg = line.length() > 5 ? line.substring(5).trim() : "";
                if ("on".equalsIgnoreCase(arg)) {
                    // 验证点：enterPlanMode / exitPlanMode 程序化切换当前会话的计划模式，并用 isPlanModeActive 读取结果。
                    agent.enterPlanMode(ctx);
                } else if ("off".equalsIgnoreCase(arg)) {
                    agent.exitPlanMode(ctx);
                }
                log.info("[plan] isPlanModeActive={}", agent.isPlanModeActive(ctx));
                continue;
            }
            if (line.startsWith("/perm")) {
                String arg = line.length() > 5 ? line.substring(5).trim().toUpperCase() : "";
                try {
                    // 验证点：PermissionMode.valueOf 校验用户输入；setPermissionMode(ctx, mode) 切换并持久化当前会话权限模式；
                    // getPermissionMode(userId, sessionId) 从底层会话状态回读，确认模式已生效。
                    PermissionMode mode = PermissionMode.valueOf(arg);
                    agent.setPermissionMode(ctx, mode);
                    log.info("[perm] 当前模式={}", agent.getPermissionMode(userId, sessionId));
                } catch (Exception e) {
                    log.info("[perm] 无效模式: {}，可选值: DEFAULT, ACCEPT_EDITS, EXPLORE, BYPASS, DONT_ASK", arg);
                }
                continue;
            }

            try {
                // 验证内容：交互式调用走同一 streamWithHitl；遇到 ASK 权限决策时通过 askYesNo 在终端收集人工确认。
                // 每次用户输入视为一次独立测试/调用，生成独立 traceId 写入 MDC 与 RuntimeContext。
                String traceId = newTraceId();
                RuntimeContext turnCtx = RuntimeContext.builder()
                        .userId(userId)
                        .sessionId(sessionId)
                        .put(RuntimeContextKeys.TRACE_ID, traceId)
                        .build();
                try (LogContext.Scope ignored = openTraceScope(traceId, userId, sessionId)) {
                    streamWithHitl(agent, line, turnCtx,
                            () -> askYesNo(scanner, "是否允许上述操作？(y/n) "), false);
                }
            } catch (Exception e) {
                log.error("[错误] 调用失败: {}", e.getMessage());
            }
        }
        log.info("已退出交互对话。");
    }

    // ==================================================================================
    // 通用：流式调用 + HITL 确认循环
    // ==================================================================================

    /**
     * 调用 Agent 的流式事件接口并自动处理 HITL 暂停：
     * <ol>
     *   <li>订阅 {@code agent.streamEvents(msg, ctx)} 并逐事件打印；</li>
     *   <li>若流中出现 {@code RequireUserConfirmEvent}，根据 {@code approver} 构造 {@code ConfirmResult}；</li>
     *   <li>把确认结果放进 {@code Msg.METADATA_CONFIRM_RESULTS} 元数据，作为新的用户消息再次调用，
     *       直到没有新的待确认事件或超过最大轮次。</li>
     * </ol>
     */
    private void streamWithHitl(
            HarnessAgent agent,
            String userInput,
            RuntimeContext ctx,
            BooleanSupplier approver,
            boolean verbose) {
        Msg nextMessage = new UserMessage(userInput);
        // 本段演示/调用的链路字段，写入 Reactor Context 供异步线程日志（EventPrinter/中间件等）使用。
        String traceId = contextString(ctx, RuntimeContextKeys.TRACE_ID);
        String userId = ctx == null || ctx.getUserId() == null ? "" : ctx.getUserId();
        String sessionId = ctx == null || ctx.getSessionId() == null ? "" : ctx.getSessionId();
        // 最多处理 5 次确认循环，避免异常情况下无限循环。
        for (int round = 0; round < 5; round++) {
            EventPrinter printer = new EventPrinter();
            final int currentRound = round;
            // 验证点：agent.streamEvents(message, ctx) 是 AgentScope 的核心流式入口，返回 Flux<AgentEvent>；
            // 一次订阅会驱动模型调用与工具执行，并依次发出 TEXT_BLOCK_DELTA / TOOL_CALL_START / TOOL_RESULT_END /
            // REQUIRE_USER_CONFIRM / AGENT_END 等事件。doOnNext 把事件交给 EventPrinter 渲染（仅首轮 verbose），
            // blockLast() 阻塞等待整条事件流结束（包括流被 HITL 暂停而结束的情况）。
            agent.streamEvents(nextMessage, ctx)
                    .doOnNext(event -> printer.onEvent(event, verbose && currentRound == 0))
                    .contextWrite(reactorContext -> reactorContext
                            .put(LogContext.TRACE_ID, traceId)
                            .put(LogContext.USER_ID, userId)
                            .put(LogContext.SESSION_ID, sessionId))
                    .blockLast();
            // 刷出 EventPrinter 行缓冲中尚未换行的尾部文本，避免后续日志与正文粘连。
            printer.ensureNewLine();

            // 验证点：consumePendingConfirm() 取出流中记录的 RequireUserConfirmEvent；
            // 若为 null 说明本轮没有待确认工具调用，调用正常结束并返回。
            RequireUserConfirmEvent confirm = printer.consumePendingConfirm();
            if (confirm == null) {
                return;
            }

            // 收集用户决策：引导模式自动同意；交互模式由 askYesNo 读取终端输入。
            boolean approved = approver.getAsBoolean();
            List<io.agentscope.core.event.ConfirmResult> results = new ArrayList<>();
            List<String> decisions = new ArrayList<>();
            for (ToolUseBlock toolCall : confirm.getToolCalls()) {
                // 验证点：ConfirmResult(approved, toolCall) 是 AgentScope 要求的恢复入参，
                // 把每个待确认工具调用与同意/拒绝决策一一绑定（包含 toolCallId，用于精确匹配暂停中的调用）。
                results.add(new io.agentscope.core.event.ConfirmResult(approved, toolCall));
                decisions.add(toolCall.getName() + "=" + (approved ? "同意" : "拒绝"));
            }
            log.info("[HITL] 用户决策: {}", decisions);

            // 恢复消息：通过元数据携带 ConfirmResult 列表；Agent 会继续执行或把拒绝结果返回给模型。
            // 若全部拒绝，StopOnAllDeniedMiddleware 会发出 RequestStopEvent，
            // 最终 GenerateReason 为 ALL_TOOLS_DENIED。
            // 验证点：Msg.METADATA_CONFIRM_RESULTS 是官方约定的 HITL 恢复键；
            // 下一轮循环把携带该 metadata 的 User 消息再次交给 streamEvents，Agent 识别后恢复被暂停的工具调用。
            Map<String, Object> metadata = Map.of(Msg.METADATA_CONFIRM_RESULTS, results);
            nextMessage = Msg.builder()
                    .name("user")
                    .role(MsgRole.USER)
                    .textContent(approved ? "用户已同意执行上述工具调用。" : "用户拒绝了上述工具调用。")
                    .metadata(metadata)
                    .build();
        }
        log.info("[HITL] 已达到最大确认轮次，停止本次调用。");
    }

    /** 交互模式下询问 y/n。 */
    private boolean askYesNo(Scanner scanner, String prompt) {
        log.info("{}", prompt);
        if (!scanner.hasNextLine()) {
            return false;
        }
        String answer = scanner.nextLine().trim().toLowerCase();
        return answer.startsWith("y") || answer.equals("是") || answer.equals("同意");
    }

    // ==================================================================================
    // 离线说明：未配置 API Key 时打印组件地图与配置方式
    // ==================================================================================

    private void printOfflineGuide() {
        log.info("\n[提示] 未找到可用模型配置（数据库 agentscope_model_config 无启用记录且 demo.model.api-key 为空），当前仅展示离线说明。");
        log.info("配置方式（任选其一）：");
        log.info("  1) 数据库：通过 ModelConfigService#saveConfig 写入 agentscope_model_config（API Key 需先配置加密环境变量"
                + " AGENTSCOPE_MODEL_CRYPTO_PASSWORD / AGENTSCOPE_MODEL_CRYPTO_SALT，以 ENC1: 密文入库）");
        log.info("  2) application.yml（或 application-local.yml）：demo.model.api-key: sk-xxxxxx");
        log.info("  3) 环境变量（Spring 宽松绑定）：export DEMO_MODEL_API_KEY=sk-xxxxxx");
        log.info("  4) 兼容占位：export DASHSCOPE_API_KEY=sk-xxxxxx");
        log.info("  5) 命令行参数：--demo.model.api-key=sk-xxxxxx");
        log.info("  # 可选属性：demo.model.provider（dashscope / openai）/ demo.model.model-name / demo.model.base-url / demo.model.stream");
        log.info("  # 注意：provider=openai 时必须配置 base-url（OpenAI 兼容端点，如 https://api.openai.com/v1）");
        log.info("\n离线组件地图（对应 Spring Bean / 代码位置）：");
        log.info("  智能体              -> AgentConfiguration#harnessAgent（HarnessAgent Bean）");
        log.info("  消息与事件          -> component.EventPrinter / AgentDemoRunner#printMessageDemo");
        log.info("  Middleware          -> AuditLogMiddleware / StopOnAllDeniedMiddleware（Spring Bean）");
        log.info("  Model               -> ModelConfiguration（ModelConfigService + ModelProvider + ReloadableModel）");
        log.info("  Permission System   -> PermissionContextState Bean / DeleteNoteTool");
        log.info("  Tool                -> WorkspaceTools / DeleteNoteTool（Spring Bean，注册进 Toolkit）");
        log.info("  上下文与 AgentState -> RuntimeContext + JdbcAgentStateStore Bean（数据库持久化，默认 SQLite）");
        log.info("  权限持久化          -> PermissionAwareAgentStateStore + JdbcPermissionStateStore Bean（权限表 agentscope_permission_state）");
        log.info("  模型配置持久化      -> JdbcModelConfigStore（模型配置表 agentscope_model_config，单条默认配置）");
        log.info("  Harness 架构        -> HarnessAgent.builder() 装配（AgentConfiguration）");
        log.info("  上下文压缩          -> CompactionConfig + ToolResultEvictionConfig（AgentConfiguration）");
        log.info("  工作区 Workspace    -> 脚手架钩子 WorkspaceInitializer + 演示初始化 DemoWorkspaceInitializer");
        log.info("  记忆 Memory         -> MemoryConfig + memory/*.md + MEMORY.md");
        log.info("  文件系统 Filesystem -> LocalFilesystemSpec（默认）/ DockerFilesystemSpec");
        log.info("  沙箱 Sandbox        -> --demo.agent.sandbox-enabled=true");
        log.info("  子 Agent Subagent   -> workspace/subagents/researcher.md + SubagentDeclaration(reviewer)");
        log.info("  技能 Skill          -> workspace/skills/weekly-report + classpath:skills/code-explainer");
        log.info("  计划模式 Plan Mode  -> enablePlanMode / enterPlanMode / exitPlanMode");
        log.info("  Channel             -> channel.ChannelDemo（ChatUiChannel + SendOptions）");

        // 即使离线也演示一次消息构造。
        printMessageDemo();
    }

    /** 生成一次独立测试/演示段落使用的随机 traceId。 */
    private static String newTraceId() {
        return TraceIds.randomTraceId();
    }

    /** 读取 RuntimeContext 中的字符串字段，缺失返回空字符串。 */
    private static String contextString(RuntimeContext ctx, String key) {
        if (ctx == null) {
            return "";
        }
        Object value = ctx.get(key);
        return value == null ? "" : value.toString();
    }

    /**
     * 打开单段演示的日志 MDC 作用域：写入 traceId、userId、sessionId，退出时恢复原值。
     *
     * @param traceId   本段独立 traceId
     * @param userId    用户标识
     * @param sessionId 会话标识（为空时不写入 MDC）
     * @return 可关闭的 MDC 作用域
     */
    private static LogContext.Scope openTraceScope(String traceId, String userId, String sessionId) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put(LogContext.TRACE_ID, traceId);
        fields.put(LogContext.USER_ID, userId);
        fields.put(LogContext.SESSION_ID, sessionId);
        return LogContext.open(fields);
    }

    /**
     * 读取指定 (userId, sessionId) 的 {@link AgentState}。
     *
     * <p>HarnessAgent 自身只暴露无参的 {@code getAgentState()}（当前调用状态）；
     * 按用户 / 会话读取状态需要经由内部的 ReActAgent 委托（{@code getDelegate()}）。
     */
    private AgentState stateOf(HarnessAgent agent, String userId, String sessionId) {
        // 验证点：getDelegate() 取得 HarnessAgent 内部委托的 ReActAgent，
        // getAgentState(userId, sessionId) 按会话键从 StateStore 读取持久化 AgentState（含 context/summary/权限/计划模式）。
        // 注意 HarnessAgent 自身无参的 getAgentState() 只返回当前单次调用状态，不能用于跨会话查询。
        return agent.getDelegate().getAgentState(userId, sessionId);
    }
}
