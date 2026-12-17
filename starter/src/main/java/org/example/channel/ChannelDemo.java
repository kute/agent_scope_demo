package org.example.channel;

import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.gateway.channel.chatui.ChatUiChannel;
import io.agentscope.harness.agent.gateway.channel.chatui.SendOptions;
import java.util.function.Consumer;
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
 */
@Component
public class ChannelDemo {

    /**
     * 运行 Channel 演示：两个用户各自拥有独立会话，并演示流式接口。
     *
     * @param agent   已构建的 HarnessAgent
     * @param onEvent 流式事件消费回调
     */
    public void run(HarnessAgent agent, Consumer<AgentEvent> onEvent) {
        System.out.println("\n========== 演示：Channel（会话路由与流式事件） ==========");

        // 绑定 ChatUiChannel：内部自动创建 Gateway、注册 Agent 并注入 Channel。
        ChatUiChannel chat = agent.channel(ChatUiChannel.create());

        String user1 = "demo-user-alice";
        String user2 = "demo-user-bob";

        // 用户 alice 的第一轮消息（同步调用，返回最终 Msg）。
        System.out.println("[channel] alice 发送: 你好，请记住我叫 Alice，我喜欢简洁的回答。");
        Msg reply1 = chat.send(SendOptions.userId(user1), "你好，请记住我叫 Alice，我喜欢简洁的回答。").block();
        System.out.println("[channel] alice 收到: " + (reply1 == null ? "(空)" : reply1.getTextContent()));

        // 同一个 userId 再次发送：Gateway 映射到同一会话，Agent 能看到上一轮内容。
        System.out.println("\n[channel] alice 继续: 我刚才说我叫什么？");
        Msg reply2 = chat.send(SendOptions.userId(user1), "我刚才说我叫什么？").block();
        System.out.println("[channel] alice 收到: " + (reply2 == null ? "(空)" : reply2.getTextContent()));

        // 另一个 userId：独立会话，不应知道 alice 的信息。
        System.out.println("\n[channel] bob 发送: 我刚才说我叫什么？");
        Msg reply3 = chat.send(SendOptions.userId(user2), "我刚才说我叫什么？").block();
        System.out.println("[channel] bob 收到: " + (reply3 == null ? "(空)" : reply3.getTextContent()));

        // 流式接口：sendStream 返回与 agent.streamEvents 一致的 AgentEvent 流。
        // SendOptions.of(userId, sessionId) 展示“同一用户多个独立会话”的用法。
        System.out.println("\n[channel] 使用 SendOptions.of(user, session) 流式发送:");
        chat.sendStream(SendOptions.of(user1, "topic-2"), "用一句话介绍计划模式（Plan Mode）。")
                .doOnNext(onEvent)
                .blockLast();
        System.out.println();
    }
}
