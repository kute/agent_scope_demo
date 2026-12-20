package org.example.scaffold.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.agentscope.core.event.AgentEndEvent;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentStartEvent;
import io.agentscope.core.event.ExceedMaxItersEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.ThinkingBlockDeltaEvent;
import io.agentscope.core.event.ThinkingBlockEndEvent;
import io.agentscope.core.event.ToolCallStartEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.message.ToolResultState;
import org.example.scaffold.runtime.contract.AgentCommand;
import org.example.scaffold.runtime.contract.AgentRuntimeEvent;
import org.junit.jupiter.api.Test;

/**
 * SDK 事件 -> 稳定运行时事件映射测试。
 */
class AgentEventMapperTest {

    private final AgentEventMapper mapper = new AgentEventMapper();
    private final AgentCommand command = new AgentCommand("run-1", "session-1", "user-1", "你好", "trace-1");

    @Test
    void shouldMapCoreLifecycleEvents() {
        AgentStartEvent start = mock(AgentStartEvent.class);
        when(start.getSessionId()).thenReturn("session-1");
        AgentRuntimeEvent.Start startEvent = assertInstanceOf(
                AgentRuntimeEvent.Start.class, mapper.map(command, start).orElseThrow());
        assertEquals("run-1", startEvent.runId());
        assertEquals("session-1", startEvent.sessionId());
        assertEquals("trace-1", startEvent.traceId());

        TextBlockDeltaEvent delta = mock(TextBlockDeltaEvent.class);
        when(delta.getDelta()).thenReturn("正文");
        AgentRuntimeEvent.Content content = assertInstanceOf(
                AgentRuntimeEvent.Content.class, mapper.map(command, delta).orElseThrow());
        assertEquals("正文", content.delta());

        ThinkingBlockDeltaEvent thinking = mock(ThinkingBlockDeltaEvent.class);
        when(thinking.getDelta()).thenReturn("思考");
        AgentRuntimeEvent.Thinking thinkingEvent = assertInstanceOf(
                AgentRuntimeEvent.Thinking.class, mapper.map(command, thinking).orElseThrow());
        assertEquals("思考", thinkingEvent.delta());

        AgentRuntimeEvent.ThinkingEnd thinkingEnd = assertInstanceOf(
                AgentRuntimeEvent.ThinkingEnd.class,
                mapper.map(command, mock(ThinkingBlockEndEvent.class)).orElseThrow());
        assertEquals("run-1", thinkingEnd.runId());

        AgentEndEvent end = mock(AgentEndEvent.class);
        when(end.getReplyId()).thenReturn("reply-1");
        AgentRuntimeEvent.End endEvent = assertInstanceOf(
                AgentRuntimeEvent.End.class, mapper.map(command, end).orElseThrow());
        assertEquals("reply-1", endEvent.replyId());
    }

    @Test
    void shouldMapToolEvents() {
        ToolCallStartEvent toolStart = mock(ToolCallStartEvent.class);
        when(toolStart.getToolCallId()).thenReturn("call-1");
        when(toolStart.getToolCallName()).thenReturn("now");
        AgentRuntimeEvent.ToolStart startEvent = assertInstanceOf(
                AgentRuntimeEvent.ToolStart.class, mapper.map(command, toolStart).orElseThrow());
        assertEquals("call-1", startEvent.toolCallId());
        assertEquals("now", startEvent.name());

        ToolResultEndEvent toolEnd = mock(ToolResultEndEvent.class);
        when(toolEnd.getToolCallId()).thenReturn("call-1");
        when(toolEnd.getToolCallName()).thenReturn("now");
        when(toolEnd.getState()).thenReturn(ToolResultState.SUCCESS);
        AgentRuntimeEvent.ToolEnd endEvent = assertInstanceOf(
                AgentRuntimeEvent.ToolEnd.class, mapper.map(command, toolEnd).orElseThrow());
        assertEquals("call-1", endEvent.toolCallId());
        assertEquals("SUCCESS", endEvent.state());
        assertEquals(0L, endEvent.durationMs());
    }

    @Test
    void shouldMapExceedMaxItersToError() {
        ExceedMaxItersEvent maxIters = mock(ExceedMaxItersEvent.class);
        when(maxIters.getCurrentIter()).thenReturn(5);
        when(maxIters.getMaxIters()).thenReturn(5);
        AgentRuntimeEvent.Error error = assertInstanceOf(
                AgentRuntimeEvent.Error.class, mapper.map(command, maxIters).orElseThrow());
        assertEquals("MAX_ITERS_EXCEEDED", error.code());
        assertTrue(error.message().contains("5"));
    }

    @Test
    void shouldIgnoreBlankDeltaAndUnknownEvent() {
        TextBlockDeltaEvent blank = mock(TextBlockDeltaEvent.class);
        when(blank.getDelta()).thenReturn("");
        assertTrue(mapper.map(command, blank).isEmpty());

        ThinkingBlockDeltaEvent nullDelta = mock(ThinkingBlockDeltaEvent.class);
        assertTrue(mapper.map(command, nullDelta).isEmpty());

        AgentEvent unknown = mock(AgentEvent.class);
        assertTrue(mapper.map(command, unknown).isEmpty());
    }
}
