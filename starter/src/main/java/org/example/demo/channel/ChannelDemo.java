package org.example.demo.channel;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.permission.PermissionMode;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.gateway.channel.chatui.ChatUiChannel;
import io.agentscope.harness.agent.gateway.channel.chatui.SendOptions;
import java.util.function.Consumer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Channel 演示（Spring Bean）：通过内置 {@link ChatUiChannel} 体验 Gateway 的会话管理能力。
 *
 * <p>Channel 在应用代码与 Agent 之间承担四件事：
 * <ul>
 *   <li><b>会话管理</b>：把每个用户对话映射到稳定的 sessionId，Agent 跨轮次保持一致记忆；</li>
 *   <li><b>会话级并发控制</b>：发往同一会话的并发消息会公平排队，避免 Agent “自己和自己竞争”；</li>
 *   <li><b>Agent 路由</b>：多 Agent 场景下按 agentId 路由到对应 Agent；</li>
 *   <li><b>出站投递</b>：Agent 的回复（含流式事件）按出站地址送回渠道。</li>
 * </ul>
 *
 * <p>{@code agent.channel(ChatUiChannel.create())} 会惰性创建内部 Gateway 并完成注册与注入，
 * 随后即可通过 {@link ChatUiChannel#send} / {@link ChatUiChannel#sendStream} 收发消息。
 * 真正的聊天 UI 适配器（HTTP/SSE / WebSocket）属于 agentscope 的 channel 扩展模块；
 * 这里直接调用 ChatUiChannel 的 Java API，等价于 UI 背后的完整 Gateway 路径。
 *
 * <p><b>HITL 说明</b>：{@code send} 是无人值守的同步调用，不会自动处理权限系统的 ASK 决策；
 * 若模型调用未获 ALLOW 的工具（如 {@code memory_save}），会抛出“Agent is paused for human-in-the-loop
 * confirmation”异常。本演示的提示词会触发长期记忆写入，因此：
 * <ol>
 *   <li>演示权限模板 {@code DemoPermissionPolicy} 已显式 ALLOW {@code memory_save} / {@code memory_get}；</li>
 *   <li>Channel 演示会话统一切换为 {@link PermissionMode#DONT_ASK}，其余未授权工具的 ASK 会降级为 DENY，
 *       不会暂停等待人工确认（无人值守场景的推荐做法）。</li>
 * </ol>
 * 实际业务中如果工具需要人工确认，应改用 {@code sendStream} 监听 {@code RequireUserConfirmEvent}，
 * 再携带 {@code ConfirmResult} 恢复，而不是降级为 DENY。
 */
@Slf4j
@Component
public class ChannelDemo {

    /**
     * 运行 Channel 演示：两个用户各自拥有独立会话，并演示流式接口。
     *
     * <p>所有调用都显式指定 sessionId：一方面演示“同一用户多个独立会话”，
     * 另一方面可在发送前为演示会话设置无人值守权限模式（DONT_ASK）。
     *
     * @param agent   已构建的 HarnessAgent
     * @param onEvent 流式事件消费回调
     */
    public void run(HarnessAgent agent, Consumer<AgentEvent> onEvent) {
        log.info("\n========== 演示：Channel（会话路由与流式事件） ==========");

        // 绑定 ChatUiChannel：内部自动创建 Gateway、注册 Agent 并注入 Channel。
        ChatUiChannel chat = agent.channel(ChatUiChannel.create());

        String user1 = "demo-user-alice";
        String user2 = "demo-user-bob";
        String aliceSession = "channel-alice-main";
        String bobSession = "channel-bob-main";
        String aliceTopicSession = "channel-alice-topic-2";

        // 用户 alice 的第一轮消息（同步调用，返回最终 Msg）。
        log.info("[channel] alice 发送: 你好，请记住我叫 Alice，我喜欢简洁的回答。");
        Msg reply1 = chat.send(
                        unattendedOptions(agent, user1, aliceSession),
                        "你好，请记住我叫 Alice，我喜欢简洁的回答。")
                .block();
        log.info("[channel] alice 收到: {}", reply1 == null ? "(空)" : reply1.getTextContent());

        // 同一个 userId + sessionId 再次发送：Agent 能看到上一轮内容。
        log.info("\n[channel] alice 继续: 我刚才说我叫什么？");
        Msg reply2 = chat.send(
                        unattendedOptions(agent, user1, aliceSession),
                        "我刚才说我叫什么？")
                .block();
        log.info("[channel] alice 收到: {}", reply2 == null ? "(空)" : reply2.getTextContent());

        // 另一个 userId：独立会话，不应知道 alice 的信息。
        log.info("\n[channel] bob 发送: 我刚才说我叫什么？");
        Msg reply3 = chat.send(
                        unattendedOptions(agent, user2, bobSession),
                        "我刚才说我叫什么？")
                .block();
        log.info("[channel] bob 收到: {}", reply3 == null ? "(空)" : reply3.getTextContent());

        // 流式接口：sendStream 返回与 agent.streamEvents 一致的 AgentEvent 流。
        // SendOptions.of(userId, sessionId) 展示“同一用户多个独立会话”的用法。
        log.info("\n[channel] 使用 SendOptions.of(user, session) 流式发送:");
        chat.sendStream(
                        unattendedOptions(agent, user1, aliceTopicSession),
                        "用一句话介绍计划模式（Plan Mode）。")
                .doOnNext(onEvent)
                .blockLast();
        log.info("");
    }

    /**
     * 构造无人值守的 Channel 发送选项：把该会话权限模式切到 DONT_ASK。
     *
     * <p>ASK 会降级为 DENY，避免同步 {@code send} 因等待人工确认而收到
     * “Agent is paused for human-in-the-loop confirmation”错误；
     * 已显式 ALLOW 的工具（如 {@code memory_save}）不受影响。
     */
    private SendOptions unattendedOptions(HarnessAgent agent, String userId, String sessionId) {
        RuntimeContext ctx = RuntimeContext.builder()
                .userId(userId)
                .sessionId(sessionId)
                .build();
        agent.setPermissionMode(ctx, PermissionMode.DONT_ASK);
        return SendOptions.of(userId, sessionId).withRuntimeContext(ctx);
    }
}
