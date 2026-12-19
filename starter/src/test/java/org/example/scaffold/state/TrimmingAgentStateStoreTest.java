package org.example.scaffold.state;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.agentscope.core.message.AssistantMessage;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.UserMessage;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionMode;
import io.agentscope.core.state.AgentState;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.core.state.PlanModeContextState;
import io.agentscope.core.state.State;
import io.agentscope.core.state.Task;
import io.agentscope.core.state.TaskContextState;
import io.agentscope.core.state.ToolContextState;
import io.agentscope.core.state.VersionedState;
import io.agentscope.harness.agent.memory.compaction.ConversationCompactor;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class TrimmingAgentStateStoreTest {

    private final AgentStateStore delegate = mock(AgentStateStore.class);

    @Test
    void trimsContextBeforePersistingAndPreservesOtherState() {
        TrimmingAgentStateStore store = new TrimmingAgentStateStore(delegate, 3);
        ToolContextState toolContext = ToolContextState.builder()
                .maxCacheFiles(120)
                .maxCacheBytes(32_000)
                .addActivatedGroup("code")
                .build();
        TaskContextState tasksContext = new TaskContextState();
        tasksContext.tasksMutable()
                .add(Task.builder().subject("sync").description("sync docs").build());
        PlanModeContextState planModeContext = new PlanModeContextState(true, "docs/plan.md");
        PermissionContextState permissionContext =
                PermissionContextState.builder().mode(PermissionMode.BYPASS).build();
        Msg summaryMessage = Msg.builder()
                .role(MsgRole.USER)
                .name(ConversationCompactor.SUMMARY_MSG_NAME)
                .content(TextBlock.builder().text("summary message").build())
                .build();
        AgentState state = AgentState.builder()
                .sessionId("session-1")
                .userId("u1")
                .summary("summary")
                .context(List.of(
                        new UserMessage("u1"),
                        summaryMessage,
                        new UserMessage("keep-u"),
                        new AssistantMessage("keep-a")))
                .replyId("reply-1")
                .curIter(3)
                .shutdownInterrupted(true)
                .permissionContext(permissionContext)
                .toolContext(toolContext)
                .tasksContext(tasksContext)
                .planModeContext(planModeContext)
                .build();
        ArgumentCaptor<State> captor = ArgumentCaptor.forClass(State.class);

        store.save("u1", "session-1", "agent_state", state);

        verify(delegate).save(eq("u1"), eq("session-1"), eq("agent_state"), captor.capture());
        AgentState persisted = (AgentState) captor.getValue();
        assertThat(persisted.getSummary()).isEqualTo("summary");
        assertThat(persisted.getContext()).hasSize(3);
        assertThat(persisted.getContext().get(0).getName())
                .isEqualTo(ConversationCompactor.SUMMARY_MSG_NAME);
        assertThat(persisted.getContext())
                .extracting(msg -> ((TextBlock) msg.getContent().get(0)).getText())
                .containsExactly("summary message", "keep-u", "keep-a");
        // 任务 / 计划 / 工具 / 权限上下文原样保留
        assertThat(persisted.getTasksContext().getTasks()).hasSize(1);
        assertThat(persisted.getPlanModeContext().isPlanActive()).isTrue();
        assertThat(persisted.getPlanModeContext().getCurrentPlanFile()).isEqualTo("docs/plan.md");
        assertThat(persisted.getToolContext().getActivatedGroups()).containsExactly("code");
        assertThat(persisted.getPermissionContext()).isSameAs(permissionContext);
        assertThat(persisted.getUserId()).isEqualTo("u1");
        assertThat(persisted.getReplyId()).isEqualTo("reply-1");
        assertThat(persisted.getCurIter()).isEqualTo(3);
        assertThat(persisted.isShutdownInterrupted()).isTrue();
    }

    @Test
    void saveIfVersionShouldTrimAndPreserveVersioning() {
        when(delegate.supportsVersioning()).thenReturn(true);
        when(delegate.saveIfVersion(any(), any(), any(), any(), org.mockito.ArgumentMatchers.anyLong()))
                .thenReturn(5L);
        TrimmingAgentStateStore store = new TrimmingAgentStateStore(delegate, 2);
        AgentState state = AgentState.builder()
                .sessionId("s1")
                .userId("u1")
                .context(List.of(
                        new UserMessage("u1"),
                        new UserMessage("u2"),
                        new UserMessage("u3")))
                .build();
        ArgumentCaptor<State> captor = ArgumentCaptor.forClass(State.class);

        long version = store.saveIfVersion("u1", "s1", "agent_state", state, 4L);

        assertThat(version).isEqualTo(5L);
        assertThat(store.supportsVersioning()).isTrue();
        verify(delegate).saveIfVersion(
                eq("u1"), eq("s1"), eq("agent_state"), captor.capture(), eq(4L));
        AgentState persisted = (AgentState) captor.getValue();
        assertThat(persisted.getContext())
                .extracting(msg -> ((TextBlock) msg.getContent().get(0)).getText())
                .containsExactly("u2", "u3");
    }

    @Test
    void saveIfVersionShouldPassThroughConflictSentinel() {
        when(delegate.supportsVersioning()).thenReturn(true);
        when(delegate.saveIfVersion(any(), any(), any(), any(), org.mockito.ArgumentMatchers.anyLong()))
                .thenReturn(AgentStateStore.UNVERSIONED);
        TrimmingAgentStateStore store = new TrimmingAgentStateStore(delegate, 2);
        AgentState state = AgentState.builder()
                .sessionId("s1")
                .context(List.of(new UserMessage("u1")))
                .build();

        long result = store.saveIfVersion("u1", "s1", "agent_state", state, 1L);

        assertThat(result).isEqualTo(AgentStateStore.UNVERSIONED);
    }

    @Test
    void keepsLatestUserMessageAndAvoidsOrphanToolMessage() {
        TrimmingAgentStateStore store = new TrimmingAgentStateStore(delegate, 2);
        Msg orphanResult = Msg.builder()
                .role(MsgRole.TOOL)
                .content(TextBlock.builder().text("old tool result").build())
                .build();
        AgentState state = AgentState.builder()
                .sessionId("s1")
                .context(List.of(
                        new UserMessage("u1"),
                        new AssistantMessage("a1"),
                        new UserMessage("u2"),
                        orphanResult,
                        new AssistantMessage("a2")))
                .build();
        ArgumentCaptor<State> captor = ArgumentCaptor.forClass(State.class);

        store.save("u1", "s1", "agent_state", state);

        verify(delegate).save(eq("u1"), eq("s1"), eq("agent_state"), captor.capture());
        AgentState persisted = (AgentState) captor.getValue();
        // u2 超出窗口时被保留；TOOL 消息不进入裁剪后缀
        assertThat(persisted.getContext())
                .extracting(Msg::getRole)
                .containsExactly(MsgRole.USER, MsgRole.ASSISTANT);
        assertThat(persisted.getContext())
                .extracting(msg -> ((TextBlock) msg.getContent().get(0)).getText())
                .containsExactly("u2", "a2");
    }

    @Test
    void persistedSuffixShouldNotStartWithToolMessage() {
        TrimmingAgentStateStore store = new TrimmingAgentStateStore(delegate, 2);
        Msg toolMessage = Msg.builder()
                .role(MsgRole.TOOL)
                .content(TextBlock.builder().text("orphan tool result").build())
                .build();
        AgentState state = AgentState.builder()
                .sessionId("s1")
                .context(List.of(
                        new AssistantMessage("a0"),
                        toolMessage,
                        new AssistantMessage("a1")))
                .build();
        ArgumentCaptor<State> captor = ArgumentCaptor.forClass(State.class);

        store.save("u1", "s1", "agent_state", state);

        verify(delegate).save(eq("u1"), eq("s1"), eq("agent_state"), captor.capture());
        AgentState persisted = (AgentState) captor.getValue();
        assertThat(persisted.getContext())
                .extracting(Msg::getRole)
                .containsExactly(MsgRole.ASSISTANT);
        assertThat(((TextBlock) persisted.getContext().get(0).getContent().get(0)).getText())
                .isEqualTo("a1");
    }

    @Test
    void keepsNonAgentStateKeysUntouched() {
        TrimmingAgentStateStore store = new TrimmingAgentStateStore(delegate, 2);
        State state = mock(State.class);

        store.save("u1", "s1", "memory_messages", state);

        verify(delegate).save("u1", "s1", "memory_messages", state);
    }

    @Test
    void zeroShouldDisableTrimming() {
        TrimmingAgentStateStore store = new TrimmingAgentStateStore(delegate, 0);
        AgentState state = AgentState.builder()
                .sessionId("s1")
                .context(List.of(new UserMessage("u1"), new AssistantMessage("a1")))
                .build();
        ArgumentCaptor<State> captor = ArgumentCaptor.forClass(State.class);

        store.save("u1", "s1", "agent_state", state);

        verify(delegate).save(eq("u1"), eq("s1"), eq("agent_state"), captor.capture());
        assertThat(((AgentState) captor.getValue()).getContext()).hasSize(2);
    }

    @Test
    void contextWithinLimitShouldStayUntouched() {
        TrimmingAgentStateStore store = new TrimmingAgentStateStore(delegate, 5);
        AgentState state = AgentState.builder()
                .sessionId("s1")
                .context(List.of(new UserMessage("u1"), new AssistantMessage("a1")))
                .build();

        store.save("u1", "s1", "agent_state", state);

        verify(delegate).save(eq("u1"), eq("s1"), eq("agent_state"), same(state));
    }

    @Test
    void shouldDelegateVersioningAndReadOperations() {
        AgentStateStore mockStore = mock(AgentStateStore.class);
        TrimmingAgentStateStore store = new TrimmingAgentStateStore(mockStore, 2);
        VersionedState<AgentState> versioned =
                new VersionedState<>(AgentState.builder().sessionId("s1").build(), 7L);
        when(mockStore.supportsVersioning()).thenReturn(true);
        when(mockStore.getVersioned("u1", "s1", "agent_state", AgentState.class))
                .thenReturn(versioned);
        when(mockStore.get("u1", "s1", "k", State.class)).thenReturn(Optional.of(mock(State.class)));
        when(mockStore.getList("u1", "s1", "k", State.class)).thenReturn(List.of());
        when(mockStore.exists("u1", "s1")).thenReturn(true);
        when(mockStore.listSessionIds("u1")).thenReturn(Set.of("s1"));

        assertThat(store.supportsVersioning()).isTrue();
        assertThat(store.getVersioned("u1", "s1", "agent_state", AgentState.class))
                .isSameAs(versioned);
        assertThat(store.get("u1", "s1", "k", State.class)).isPresent();
        assertThat(store.getList("u1", "s1", "k", State.class)).isEmpty();
        assertThat(store.exists("u1", "s1")).isTrue();
        assertThat(store.listSessionIds("u1")).containsExactly("s1");

        State raw = mock(State.class);
        List<State> rawList = List.of(raw);
        store.save("u1", "s1", "k", rawList);
        verify(mockStore).save(eq("u1"), eq("s1"), eq("k"), same(rawList));
        store.delete("u1", "s1", "k");
        verify(mockStore).delete("u1", "s1", "k");
        store.delete("u1", "s1");
        verify(mockStore).delete("u1", "s1");
        store.close();
        verify(mockStore).close();
    }
}
