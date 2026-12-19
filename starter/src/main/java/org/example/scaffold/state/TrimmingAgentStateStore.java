package org.example.scaffold.state;

import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.state.AgentState;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.core.state.State;
import io.agentscope.core.state.VersionedState;
import io.agentscope.harness.agent.memory.compaction.ConversationCompactor;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 限制 {@link AgentState} 落库上下文大小的 {@link AgentStateStore} 装饰器。
 *
 * <p>只做消息选择，不修改消息内容：超过上限时保留 compaction 摘要消息和最近的上下文消息，
 * 并尽量保留最近一条 user 消息；裁剪后的后缀不从未配对的 TOOL 消息开始。
 * 其余 AgentState 字段（权限、任务、计划模式、工具上下文等）原样保留。
 *
 * <p>完整委托版本能力（{@link #supportsVersioning} / {@link #getVersioned} / {@link #saveIfVersion}），
 * 避免因为套了一层装饰器而丢失 JDBC 存储的 CAS 乐观并发控制。
 */
public class TrimmingAgentStateStore implements AgentStateStore {

    /** AgentState 在存储中的 key（与 ReActAgent 内部约定一致）。 */
    private static final String AGENT_STATE_KEY = "agent_state";

    private final AgentStateStore delegate;
    /** 落库保留的上下文消息数；0 表示关闭裁剪。 */
    private final int contextKeepMessages;

    public TrimmingAgentStateStore(AgentStateStore delegate, int contextKeepMessages) {
        this.delegate = Objects.requireNonNull(delegate, "delegate 不能为空");
        if (contextKeepMessages < 0) {
            throw new IllegalArgumentException("contextKeepMessages 不能小于 0");
        }
        this.contextKeepMessages = contextKeepMessages;
    }

    @Override
    public void save(String userId, String sessionId, String key, State value) {
        if (isAgentState(key, value)) {
            delegate.save(userId, sessionId, key, trim((AgentState) value));
            return;
        }
        delegate.save(userId, sessionId, key, value);
    }

    @Override
    public boolean supportsVersioning() {
        return delegate.supportsVersioning();
    }

    @Override
    public <T extends State> VersionedState<T> getVersioned(
            String userId, String sessionId, String key, Class<T> type) {
        return delegate.getVersioned(userId, sessionId, key, type);
    }

    @Override
    public long saveIfVersion(
            String userId, String sessionId, String key, State value, long expectedVersion) {
        if (isAgentState(key, value)) {
            return delegate.saveIfVersion(
                    userId, sessionId, key, trim((AgentState) value), expectedVersion);
        }
        return delegate.saveIfVersion(userId, sessionId, key, value, expectedVersion);
    }

    @Override
    public void save(String userId, String sessionId, String key, List<? extends State> values) {
        delegate.save(userId, sessionId, key, values);
    }

    @Override
    public <T extends State> Optional<T> get(
            String userId, String sessionId, String key, Class<T> type) {
        return delegate.get(userId, sessionId, key, type);
    }

    @Override
    public <T extends State> List<T> getList(
            String userId, String sessionId, String key, Class<T> itemType) {
        return delegate.getList(userId, sessionId, key, itemType);
    }

    @Override
    public boolean exists(String userId, String sessionId) {
        return delegate.exists(userId, sessionId);
    }

    @Override
    public void delete(String userId, String sessionId) {
        delegate.delete(userId, sessionId);
    }

    @Override
    public void delete(String userId, String sessionId, String key) {
        delegate.delete(userId, sessionId, key);
    }

    @Override
    public Set<String> listSessionIds(String userId) {
        return delegate.listSessionIds(userId);
    }

    @Override
    public void close() {
        delegate.close();
    }

    private static boolean isAgentState(String key, Object value) {
        return AGENT_STATE_KEY.equals(key) && value instanceof AgentState;
    }

    /** 只替换 context，其余 AgentState 字段（权限、任务、计划、工具上下文等）原样保留。 */
    private AgentState trim(AgentState state) {
        List<Msg> context = state.getContext();
        if (contextKeepMessages <= 0 || context == null || context.size() <= contextKeepMessages) {
            return state;
        }
        return AgentState.builder()
                .sessionId(state.getSessionId())
                .userId(state.getUserId())
                .summary(state.getSummary())
                .context(trimContext(context))
                .replyId(state.getReplyId())
                .curIter(state.getCurIter())
                .shutdownInterrupted(state.isShutdownInterrupted())
                .permissionContext(state.getPermissionContext())
                .toolContext(state.getToolContext())
                .tasksContext(state.getTasksContext())
                .planModeContext(state.getPlanModeContext())
                .build();
    }

    private List<Msg> trimContext(List<Msg> context) {
        Msg summary = findLatestSummaryMessage(context);
        List<Msg> conversation = context.stream()
                .filter(msg -> !isSummaryMessage(msg))
                .toList();
        int budget = contextKeepMessages - (summary == null ? 0 : 1);
        List<Msg> persisted = new ArrayList<>();
        if (summary != null) {
            persisted.add(summary);
        }
        if (budget <= 0) {
            return persisted;
        }

        int tail = Math.max(0, conversation.size() - budget);
        // 尽量保留最近一条 user 消息，确保裁剪后的上下文仍有任务锚点。
        int latestUser = conversation.size() - 1;
        while (latestUser >= 0 && conversation.get(latestUser).getRole() != MsgRole.USER) {
            latestUser--;
        }
        if (latestUser >= 0 && latestUser < tail) {
            persisted.add(conversation.get(latestUser));
            tail++;
        }

        // 裁剪后的后缀不能从工具结果中间开始，否则会留下孤立的 TOOL 消息。
        while (tail < conversation.size() && conversation.get(tail).getRole() == MsgRole.TOOL) {
            tail++;
        }
        for (int i = tail; i < conversation.size(); i++) {
            persisted.add(conversation.get(i));
        }
        return persisted;
    }

    private static Msg findLatestSummaryMessage(List<Msg> context) {
        for (int i = context.size() - 1; i >= 0; i--) {
            Msg message = context.get(i);
            if (isSummaryMessage(message)) {
                return message;
            }
        }
        return null;
    }

    private static boolean isSummaryMessage(Msg message) {
        return ConversationCompactor.SUMMARY_MSG_NAME.equals(message.getName());
    }
}
