package org.example.scaffold.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEndEvent;
import io.agentscope.core.event.ConfirmResult;
import io.agentscope.core.event.RequireUserConfirmEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolCallState;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.state.AgentState;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.harness.agent.HarnessAgent;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.example.scaffold.runtime.contract.AgentCommand;
import org.example.scaffold.runtime.contract.AgentConfirmation;
import org.example.scaffold.runtime.contract.AgentPendingToolCall;
import org.example.scaffold.runtime.contract.AgentRuntimeEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Flux;

/**
 * 人工确认（HITL）链路测试：待确认读取、暂停事件映射、确认恢复与「未确认不崩溃」保护。
 */
class HitlConfirmationTest {

    private static final String USER_ID = "u-1";
    private static final String SESSION_ID = "s-1";

    private AgentStateStore stateStore;
    private AgentFactory agentFactory;
    private HarnessAgent agent;
    private DefaultAgentRuntime runtime;

    @BeforeEach
    void setUp() {
        stateStore = mock(AgentStateStore.class);
        agentFactory = mock(AgentFactory.class);
        agent = mock(HarnessAgent.class);
        runtime = new DefaultAgentRuntime(
                agentFactory,
                new AgentEventMapper(),
                new ReActTraceCollector(),
                new PendingConfirmationService(stateStore));
    }

    @Test
    void shouldReadAskingToolCallsFromPersistedState() {
        stubState(askingBlock("call-1", "execute"));

        List<AgentPendingToolCall> pending =
                new PendingConfirmationService(stateStore).find(USER_ID, SESSION_ID);

        assertEquals(1, pending.size());
        assertEquals("call-1", pending.get(0).toolCallId());
        assertEquals("execute", pending.get(0).name());
        assertTrue(pending.get(0).inputJson().contains("ls"));
    }

    @Test
    void shouldIgnoreNonAskingToolCalls() {
        ToolUseBlock finished = new ToolUseBlock(
                "call-2", "execute", Map.of("command", "ls"), null, null, ToolCallState.ALLOWED);
        stubState(finished);

        assertTrue(new PendingConfirmationService(stateStore).find(USER_ID, SESSION_ID).isEmpty());
    }

    @Test
    void shouldMapRequireUserConfirmEvent() {
        RequireUserConfirmEvent event =
                new RequireUserConfirmEvent("reply-1", List.of(askingBlock("call-1", "execute")));

        AgentRuntimeEvent mapped = new AgentEventMapper()
                .map(new AgentCommand("run-1", SESSION_ID, USER_ID, "你好", "trace-1"), event)
                .orElseThrow();

        AgentRuntimeEvent.ConfirmRequired confirm =
                assertInstanceOf(AgentRuntimeEvent.ConfirmRequired.class, mapped);
        assertEquals(1, confirm.pending().size());
        assertEquals("call-1", confirm.pending().get(0).toolCallId());
    }

    @Test
    void shouldRejectPlainMessageWhenConfirmationPending() {
        stubState(askingBlock("call-1", "execute"));
        AgentCommand command = new AgentCommand("run-1", SESSION_ID, USER_ID, "继续", "trace-1");

        List<AgentRuntimeEvent> events = runtime.stream(command).collectList().block();

        assertTrue(events != null && events.size() == 2);
        AgentRuntimeEvent.ConfirmRequired confirm =
                assertInstanceOf(AgentRuntimeEvent.ConfirmRequired.class, events.get(0));
        assertEquals("call-1", confirm.pending().get(0).toolCallId());
        AgentRuntimeEvent.Error error = assertInstanceOf(AgentRuntimeEvent.Error.class, events.get(1));
        assertEquals("CONFIRMATION_REQUIRED", error.code());
        // 关键保护：未确认时不得创建 Agent，避免 SDK 抛出 IllegalStateException。
        verify(agentFactory, never()).create(any());
    }

    @Test
    void shouldResumeWithConfirmResultsWhenConfirmed() {
        stubState(askingBlock("call-1", "execute"));
        when(agentFactory.create(any())).thenReturn(agent);
        AgentEndEvent end = mock(AgentEndEvent.class);
        when(end.getReplyId()).thenReturn("reply-1");
        when(agent.streamEvents(any(Msg.class), any(RuntimeContext.class)))
                .thenReturn(Flux.just(end));

        AgentCommand command = new AgentCommand(
                "run-2",
                SESSION_ID,
                USER_ID,
                "已允许执行待确认的工具调用",
                "trace-1",
                List.of(),
                List.of(new AgentConfirmation("call-1", true, null)));

        List<AgentRuntimeEvent> events = runtime.stream(command).collectList().block();

        assertTrue(events != null && !events.isEmpty());
        ArgumentCaptor<Msg> captor = ArgumentCaptor.forClass(Msg.class);
        verify(agent).streamEvents(captor.capture(), any(RuntimeContext.class));
        Msg input = captor.getValue();
        Object raw = input.getMetadata().get(Msg.METADATA_CONFIRM_RESULTS);
        List<?> results = assertInstanceOf(List.class, raw);
        assertEquals(1, results.size());
        ConfirmResult result = assertInstanceOf(ConfirmResult.class, results.get(0));
        assertTrue(result.isConfirmed());
        assertEquals("call-1", result.getToolCall().getId());
        // 恢复消息不携带正文，避免状态变化时把说明文案写入会话上下文。
        assertTrue(input.getContent().isEmpty());
    }

    @Test
    void shouldRejectConfirmationForUnknownToolCall() {
        stubState(askingBlock("call-1", "execute"));
        AgentCommand command = new AgentCommand(
                "run-3",
                SESSION_ID,
                USER_ID,
                "已允许执行待确认的工具调用",
                "trace-1",
                List.of(),
                List.of(new AgentConfirmation("call-unknown", true, null)));

        List<AgentRuntimeEvent> events = runtime.stream(command).collectList().block();

        assertTrue(events != null && events.size() == 1);
        AgentRuntimeEvent.Error error = assertInstanceOf(AgentRuntimeEvent.Error.class, events.get(0));
        assertEquals("CONFIRMATION_INVALID", error.code());
        verify(agentFactory, never()).create(any());
    }

    @Test
    void shouldRejectConfirmationWhenNothingPending() {
        stubState((ToolUseBlock) null);
        AgentCommand command = new AgentCommand(
                "run-4",
                SESSION_ID,
                USER_ID,
                "已允许执行待确认的工具调用",
                "trace-1",
                List.of(),
                List.of(new AgentConfirmation("call-1", true, null)));

        List<AgentRuntimeEvent> events = runtime.stream(command).collectList().block();

        assertTrue(events != null && events.size() == 1);
        AgentRuntimeEvent.Error error = assertInstanceOf(AgentRuntimeEvent.Error.class, events.get(0));
        assertEquals("CONFIRMATION_NOT_PENDING", error.code());
    }

    @Test
    void shouldRejectDuplicateConfirmation() {
        List<ToolUseBlock> asking = List.of(askingBlock("call-1", "execute"));
        AgentCommand command = new AgentCommand(
                "run-5",
                SESSION_ID,
                USER_ID,
                "已允许执行待确认的工具调用",
                "trace-1",
                List.of(),
                List.of(
                        new AgentConfirmation("call-1", true, null),
                        new AgentConfirmation("call-1", false, "重复")));

        assertThrows(
                IllegalArgumentException.class,
                () -> DefaultAgentRuntime.buildConfirmationMessage(command, asking));
    }

    @Test
    void shouldIgnoreAskingToolCallThatAlreadyHasResult() {
        // 拒绝（DENIED）时 SDK 只追加 DENIED 的 tool_result，不会修改 tool_use 的 ASKING 状态；
        // 已有结果的调用不能再算待确认，否则会话会被永久卡住。
        ToolUseBlock asking = askingBlock("call-1", "execute");
        ToolResultBlock denied = ToolResultBlock.text("用户拒绝执行该工具调用")
                .withIdAndName("call-1", "execute")
                .withState(ToolResultState.DENIED);
        Msg assistant = Msg.builder()
                .role(MsgRole.ASSISTANT)
                .name("agent")
                .content(List.of(asking))
                .build();
        Msg tool = Msg.builder()
                .role(MsgRole.TOOL)
                .name("agent")
                .content(List.of(denied))
                .build();
        AgentState state = AgentState.builder()
                .sessionId(SESSION_ID)
                .userId(USER_ID)
                .context(List.of(assistant, tool))
                .build();
        when(stateStore.get(eq(USER_ID), eq(SESSION_ID), eq("agent_state"), eq(AgentState.class)))
                .thenReturn(Optional.of(state));

        assertTrue(new PendingConfirmationService(stateStore).find(USER_ID, SESSION_ID).isEmpty());

        // 普通消息也应正常放行（不再要求确认）。
        when(agentFactory.create(any())).thenReturn(agent);
        AgentEndEvent end = mock(AgentEndEvent.class);
        when(end.getReplyId()).thenReturn("reply-1");
        when(agent.streamEvents(any(Msg.class), any(RuntimeContext.class)))
                .thenReturn(Flux.just(end));

        List<AgentRuntimeEvent> events = runtime
                .stream(new AgentCommand("run-6", SESSION_ID, USER_ID, "继续", "trace-1"))
                .collectList()
                .block();

        assertTrue(events != null && !events.isEmpty());
        assertTrue(events.stream().noneMatch(event -> event instanceof AgentRuntimeEvent.ConfirmRequired));
        verify(agent).streamEvents(any(Msg.class), any(RuntimeContext.class));
    }

    private void stubState(ToolUseBlock block) {
        Msg assistant = Msg.builder()
                .role(MsgRole.ASSISTANT)
                .name("agent")
                .content(block == null ? List.of(TextBlock.builder().text("无工具调用").build()) : List.of(block))
                .build();
        AgentState state = AgentState.builder()
                .sessionId(SESSION_ID)
                .userId(USER_ID)
                .context(List.of(assistant))
                .build();
        when(stateStore.get(eq(USER_ID), eq(SESSION_ID), eq("agent_state"), eq(AgentState.class)))
                .thenReturn(Optional.of(state));
    }

    private static ToolUseBlock askingBlock(String id, String name) {
        return new ToolUseBlock(
                id, name, Map.of("command", "ls -la"), null, null, ToolCallState.ASKING);
    }
}
