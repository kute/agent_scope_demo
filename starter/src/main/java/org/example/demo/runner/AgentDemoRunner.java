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
import java.util.List;
import java.util.Map;
import java.util.Scanner;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.example.demo.channel.ChannelDemo;
import org.example.scaffold.component.EventPrinter;
import org.example.scaffold.properties.AgentProperties;
import org.example.scaffold.properties.ModelProperties;
import org.example.demo.init.DemoPermissionPolicy;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * 演示运行器（Spring 的 {@code ApplicationRunner}）：容器启动完成后自动执行。
 *
 * <p>覆盖截图要求的全部内容：
 * <ul>
 *   <li><b>核心组件</b>：智能体、消息与事件、Middleware、Model、Permission System、Tool、上下文与 AgentState；</li>
 *   <li><b>Harness 能力</b>：Harness 架构、上下文压缩、工作区、记忆、文件系统、沙箱、子 Agent、
 *       技能、计划模式、Channel。</li>
 * </ul>
 *
 * <p>运行参数：
 * <ul>
 *   <li>{@code --chat}：进入交互对话模式（默认执行引导式自动演示）；</li>
 *   <li>{@code --demo.agent.sandbox-enabled=true}：切换为 Docker 沙箱文件系统；</li>
 *   <li>{@code --demo.agent.workspace=...} 等任意 {@code demo.agent.*} 均可通过命令行/环境变量覆盖。</li>
 * </ul>
 */
@Slf4j
@Component
public class AgentDemoRunner implements ApplicationRunner {

    /** Agent 配置（由 application.yml 的 demo.agent.* 绑定）。 */
    private final AgentProperties properties;
    /** 模型配置（由 application.yml 的 demo.model.* 绑定）。 */
    private final ModelProperties modelProperties;
    /** 条件装配的 HarnessAgent：未配置 API Key 时 provider 中不存在 Bean。 */
    private final ObjectProvider<HarnessAgent> agentProvider;
    /** Channel 演示组件。 */
    private final ChannelDemo channelDemo;

    public AgentDemoRunner(
            AgentProperties properties,
            ModelProperties modelProperties,
            ObjectProvider<HarnessAgent> agentProvider,
            ChannelDemo channelDemo) {
        this.properties = properties;
        this.modelProperties = modelProperties;
        this.agentProvider = agentProvider;
        this.channelDemo = channelDemo;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        log.info("============================================================");
        log.info(" AgentScope Java 2.0.5 基础 Agent 演示（Spring Boot）");
        log.info("============================================================");

        boolean chatMode = args.containsOption("chat");

        // 1. 从 Spring 容器获取 HarnessAgent；未配置 API Key 时条件装配不生效，进入离线说明模式。
        HarnessAgent agent = agentProvider.getIfAvailable();
        if (agent == null) {
            printOfflineGuide();
            return;
        }

        // 2. 打印装配概览（各 Bean / Toolkit / 工作区 / 消息与事件示例）。
        printAgentOverview(agent);

        // 3. 交互对话或引导式自动演示。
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
        log.info("\n========== 概览：Agent 组件与 Harness 能力 ==========");
        log.info("Agent 名称          : {}", agent.getName());
        log.info("Agent ID            : {}", agent.getAgentId());
        log.info("模型                : {} / {}（配置前缀 demo.model.*）",
                modelProperties.getProvider(), modelProperties.getModelName());
        log.info("最大迭代轮数        : {}", agent.getMaxIters());
        log.info("工作区目录          : {}", agent.getWorkspaceManager().getWorkspace());
        log.info("状态存储            : {}（数据库持久化：agentscope_sessions + agentscope_permission_state）",
                agent.getStateStore().getClass().getSimpleName());
        log.info("文件系统实现        : {}",
                agent.getWorkspaceManager().getFilesystem().getClass().getSimpleName());
        log.info("已注册中间件        : AuditLogMiddleware(order=100) + StopOnAllDeniedMiddleware");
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
        log.info("权限模式（初始）    : {}",
                DemoPermissionPolicy.describe(
                                stateOf(agent, "demo-user", "demo-session-1").getPermissionContext())
                        .replace("\n", " | "));
        log.info("Toolkit 全部工具    : {}", agent.getToolkit().getToolNames());

        // 消息与事件的构造示例（不需要调用模型即可验证）。
        printMessageDemo();

        // 展示工作区文件清单（前两层深度）。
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
        // Msg 由 Role + ContentBlock 列表组成；UserMessage 是 Msg 的便捷子类。
        Msg userMsg = new UserMessage("你好，请介绍一下你自己。");
        Msg assistantMsg = Msg.builder()
                .role(MsgRole.ASSISTANT)
                // 一个 Msg 可包含多个 ContentBlock（文本、图片、工具调用、工具结果、思考等）。
                .content(TextBlock.builder().text("我是基于 AgentScope Java 2.0.5 的演示助手。").build())
                .build();
        log.info("[消息示例] user.role={}, user.text={}",
                userMsg.getRole(), userMsg.getTextContent());
        log.info("[消息示例] assistant.role={}, blocks={}, text={}",
                assistantMsg.getRole(), assistantMsg.getContent().size(), assistantMsg.getTextContent());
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
        RuntimeContext ctx = RuntimeContext.builder()
                .userId(userId)
                .sessionId(sessionId)
                // RuntimeContext 是单次调用内的上下文，可放自定义属性，工具与中间件都能读取。
                .put("demo.scene", "guided-demo")
                .build();

        // ---------- 1. 基础 ReAct 循环：工具调用 + 流式事件 + 中间件 ----------
        log.info("\n========== 演示 1：ReAct 循环 / 工具 / 中间件 / 消息与事件 ==========");
        String prompt1 = "请完成两件小事：1) 调用 calculate 计算 (12+8)*3/5；"
                + "2) 调用 get_current_time 查询 Asia/Shanghai 当前时间。最后用一句话总结。";
        streamWithHitl(agent, prompt1, ctx, () -> true, true);

        // ---------- 2. 权限系统 + HITL 人工确认 ----------
        log.info("\n========== 演示 2：Permission System + HITL 人工确认 ==========");
        String prompt2 = "请依次做两件事：1) 调用 save_note，标题为 meeting，内容为“周会纪要：周四下午三点”；"
                + "2) 调用 delete_note 删除路径 demo-user/meeting.md。";
        streamWithHitl(agent, prompt2, ctx, () -> true, true);

        // ---------- 3. 上下文与 AgentState：跨轮次持久化 + 会话隔离 ----------
        log.info("\n========== 演示 3：上下文与 AgentState（持久化 + 会话隔离） ==========");
        AgentState state = stateOf(agent, userId, sessionId);
        log.info("[state] 会话 {} 当前上下文消息数={}, summary={}",
                sessionId, state.getContext().size(),
                state.getSummary() == null ? "(无)" : state.getSummary());

        String prompt3 = "不调用工具，仅根据我们当前的对话回答：刚才让你保存的笔记标题是什么？";
        streamWithHitl(agent, prompt3, ctx, () -> true, false);

        // 新会话：上下文为空，不应知道上一个会话的笔记标题。
        RuntimeContext otherSession = RuntimeContext.builder()
                .userId(userId)
                .sessionId("demo-session-2")
                .build();
        log.info("\n[state] 新会话 demo-session-2 的上下文消息数={}（应为 0，实现会话隔离）",
                stateOf(agent, userId, "demo-session-2").getContext().size());
        String prompt4 = "不调用工具，仅回答：你知道我刚才保存的笔记标题吗？不知道请直接说不知道。";
        streamWithHitl(agent, prompt4, otherSession, () -> true, false);

        // ---------- 4. Plan Mode：程序化进入 / 退出 + 对话中写计划 ----------
        log.info("\n========== 演示 4：Plan Mode 计划模式 ==========");
        RuntimeContext planCtx = RuntimeContext.builder().userId(userId).sessionId("plan-session").build();
        log.info("[plan] 进入前 isPlanModeActive={}", agent.isPlanModeActive(planCtx));
        agent.enterPlanMode(planCtx);
        log.info("[plan] 已进入计划模式（只读阶段）isPlanModeActive={}", agent.isPlanModeActive(planCtx));
        agent.exitPlanMode(planCtx);
        log.info("[plan] 程序化退出后 isPlanModeActive={}（程序化退出不触发 HITL；模型调用 plan_exit 时才需要用户确认）",
                agent.isPlanModeActive(planCtx));

        log.info("\n[plan] 让模型在对话中演示 Plan Mode（进入 -> plan_write 写 plans/PLAN.md）：");
        String planPrompt = "请进入计划模式（调用 plan_enter），把我的需求“整理本项目的组件说明文档”写成一份简短计划"
                + "（调用 plan_write 写入 plans/PLAN.md），先不要退出计划模式。";
        streamWithHitl(agent, planPrompt, planCtx, () -> true, false);
        log.info("[plan] 计划模式状态={}，plans/PLAN.md 是否存在={}",
                agent.isPlanModeActive(planCtx),
                Files.exists(agent.getWorkspaceManager().getWorkspace().resolve("plans/PLAN.md")));

        // ---------- 5. Channel：会话路由 + 每用户独立会话 ----------
        EventPrinter channelPrinter = new EventPrinter();
        channelDemo.run(agent, event -> channelPrinter.onEvent(event, false));
    }

    // ==================================================================================
    // 演示三：交互式对话
    // ==================================================================================

    private void runInteractiveChat(HarnessAgent agent) {
        String userId = "cli-user";
        String sessionId = "cli-session";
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
                AgentState st = stateOf(agent, userId, sessionId);
                log.info("[state] context 消息数={}, summary={}, permissionMode={}, planMode={}",
                        st.getContext().size(), st.getSummary(),
                        agent.getPermissionMode(userId, sessionId), agent.isPlanModeActive(ctx));
                continue;
            }
            if ("/clear".equals(line)) {
                agent.clearContext(ctx);
                log.info("[state] 已清空当前会话上下文。");
                continue;
            }
            if (line.startsWith("/plan")) {
                String arg = line.length() > 5 ? line.substring(5).trim() : "";
                if ("on".equalsIgnoreCase(arg)) {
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
                    PermissionMode mode = PermissionMode.valueOf(arg);
                    agent.setPermissionMode(ctx, mode);
                    log.info("[perm] 当前模式={}", agent.getPermissionMode(userId, sessionId));
                } catch (Exception e) {
                    log.info("[perm] 无效模式: {}，可选值: DEFAULT, ACCEPT_EDITS, EXPLORE, BYPASS, DONT_ASK", arg);
                }
                continue;
            }

            try {
                streamWithHitl(agent, line, ctx,
                        () -> askYesNo(scanner, "是否允许上述操作？(y/n) "), false);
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
        // 最多处理 5 次确认循环，避免异常情况下无限循环。
        for (int round = 0; round < 5; round++) {
            EventPrinter printer = new EventPrinter();
            final int currentRound = round;
            agent.streamEvents(nextMessage, ctx)
                    .doOnNext(event -> printer.onEvent(event, verbose && currentRound == 0))
                    .blockLast();
            printer.ensureNewLine();

            RequireUserConfirmEvent confirm = printer.consumePendingConfirm();
            if (confirm == null) {
                return;
            }

            boolean approved = approver.getAsBoolean();
            List<io.agentscope.core.event.ConfirmResult> results = new ArrayList<>();
            List<String> decisions = new ArrayList<>();
            for (ToolUseBlock toolCall : confirm.getToolCalls()) {
                results.add(new io.agentscope.core.event.ConfirmResult(approved, toolCall));
                decisions.add(toolCall.getName() + "=" + (approved ? "同意" : "拒绝"));
            }
            log.info("[HITL] 用户决策: {}", decisions);

            // 恢复消息：通过元数据携带 ConfirmResult 列表；Agent 会继续执行或把拒绝结果返回给模型。
            // 若全部拒绝，StopOnAllDeniedMiddleware 会发出 RequestStopEvent，
            // 最终 GenerateReason 为 ALL_TOOLS_DENIED。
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
        log.info("\n[提示] Spring 属性 demo.model.api-key 为空，当前仅展示离线说明。");
        log.info("配置方式（任选其一）：");
        log.info("  1) application.yml（或 application-local.yml）：demo.model.api-key: sk-xxxxxx");
        log.info("  2) 环境变量（Spring 宽松绑定）：export DEMO_MODEL_API_KEY=sk-xxxxxx");
        log.info("  3) 兼容占位：export DASHSCOPE_API_KEY=sk-xxxxxx");
        log.info("  4) 命令行参数：--demo.model.api-key=sk-xxxxxx");
        log.info("  # 可选属性：demo.model.provider（dashscope / openai）/ demo.model.model-name / demo.model.base-url / demo.model.stream");
        log.info("  # 注意：provider=openai 时必须配置 demo.model.base-url（OpenAI 兼容端点，如 https://api.openai.com/v1）");
        log.info("\n离线组件地图（对应 Spring Bean / 代码位置）：");
        log.info("  智能体              -> AgentConfiguration#harnessAgent（HarnessAgent Bean）");
        log.info("  消息与事件          -> component.EventPrinter / AgentDemoRunner#printMessageDemo");
        log.info("  Middleware          -> AuditLogMiddleware / StopOnAllDeniedMiddleware（Spring Bean）");
        log.info("  Model               -> AgentConfiguration#agentModel（条件装配的 Model Bean）");
        log.info("  Permission System   -> PermissionContextState Bean / DeleteNoteTool");
        log.info("  Tool                -> WorkspaceTools / DeleteNoteTool（Spring Bean，注册进 Toolkit）");
        log.info("  上下文与 AgentState -> RuntimeContext + JdbcAgentStateStore Bean（数据库持久化，默认 SQLite）");
        log.info("  权限持久化          -> PermissionAwareAgentStateStore + JdbcPermissionStateStore Bean（权限表 agentscope_permission_state）");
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

    /**
     * 读取指定 (userId, sessionId) 的 {@link AgentState}。
     *
     * <p>HarnessAgent 自身只暴露无参的 {@code getAgentState()}（当前调用状态）；
     * 按用户 / 会话读取状态需要经由内部的 ReActAgent 委托（{@code getDelegate()}）。
     */
    private AgentState stateOf(HarnessAgent agent, String userId, String sessionId) {
        return agent.getDelegate().getAgentState(userId, sessionId);
    }
}
