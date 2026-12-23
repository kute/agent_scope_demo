package org.example.scaffold.runtime;

import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.state.AgentState;
import io.agentscope.core.state.AgentStateStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;

/**
 * 读取会话中挂起的外部执行工具调用。
 *
 * <p>SDK 在外部执行工具（{@code externalTool=true}）调用后会写入一条 assistant 消息，
 * 其中包含 {@link ToolUseBlock} 与标记为 suspended 的 {@link ToolResultBlock}，
 * 同时在 assistant 消息 metadata 中记录请求 replyId。本服务只读解析这部分状态，
 * 供运行时在恢复前校验，也供接口层还原待外部执行清单。
 */
@Slf4j
public class PendingExternalExecutionService {

    private static final String AGENT_STATE_KEY = "agent_state";

    private final AgentStateStore stateStore;

    /**
     * 创建待外部执行查询服务。
     *
     * @param stateStore Agent 状态存储
     */
    public PendingExternalExecutionService(AgentStateStore stateStore) {
        this.stateStore = stateStore;
    }

    /**
     * 查询会话中等待外部执行的工具调用。
     *
     * @param userId    用户标识
     * @param sessionId 会话标识
     * @return 待外部执行快照；无挂起或读取失败时返回空快照
     */
    public Snapshot pending(String userId, String sessionId) {
        if (stateStore == null || sessionId == null || sessionId.isBlank()) {
            return Snapshot.empty();
        }
        AgentState state;
        try {
            Optional<AgentState> loaded =
                    stateStore.get(userId, sessionId, AGENT_STATE_KEY, AgentState.class);
            state = loaded == null ? null : loaded.orElse(null);
        } catch (RuntimeException e) {
            log.warn("[external] 读取会话状态失败，按无待外部执行处理：sessionId={}，error={}",
                    sessionId, e.getClass().getSimpleName());
            return Snapshot.empty();
        }
        if (state == null || state.getContext() == null || state.getContext().isEmpty()) {
            return Snapshot.empty();
        }
        Msg lastAssistant = null;
        for (int i = state.getContext().size() - 1; i >= 0; i--) {
            Msg message = state.getContext().get(i);
            if (message != null && message.getRole() == MsgRole.ASSISTANT) {
                lastAssistant = message;
                break;
            }
        }
        if (lastAssistant == null) {
            return Snapshot.empty();
        }
        List<ToolUseBlock> toolUses = lastAssistant.getContentBlocks(ToolUseBlock.class);
        if (toolUses == null || toolUses.isEmpty()) {
            return Snapshot.empty();
        }
        List<ToolResultBlock> suspended = new ArrayList<>();
        for (ContentBlock block : lastAssistant.getContent()) {
            if (block instanceof ToolResultBlock result && result.isSuspended()) {
                suspended.add(result);
            }
        }
        if (suspended.isEmpty()) {
            return Snapshot.empty();
        }
        // 仅保留存在挂起结果的工具调用，避免误伤其他已完成的调用。
        List<String> suspendedIds = suspended.stream().map(ToolResultBlock::getId).toList();
        List<ToolUseBlock> calls = toolUses.stream()
                .filter(block -> suspendedIds.contains(block.getId()))
                .toList();
        if (calls.isEmpty()) {
            return Snapshot.empty();
        }
        String replyId = null;
        if (lastAssistant.getMetadata() != null) {
            Object value = lastAssistant.getMetadata()
                    .get(Msg.METADATA_EXTERNAL_EXECUTION_REQUEST_REPLY_ID);
            if (value instanceof String text && !text.isBlank()) {
                replyId = text;
            }
        }
        return new Snapshot(replyId, List.copyOf(calls));
    }

    /**
     * 待外部执行快照。
     *
     * @param replyId SDK 请求回复标识，可为空
     * @param calls   挂起的工具调用列表
     */
    public record Snapshot(String replyId, List<ToolUseBlock> calls) {

        /** 空快照。 */
        public static Snapshot empty() {
            return new Snapshot(null, List.of());
        }

        /** 是否存在待外部执行的调用。 */
        public boolean hasPending() {
            return calls != null && !calls.isEmpty();
        }
    }
}
