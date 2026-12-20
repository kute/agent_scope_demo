package org.example.scaffold.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEndEvent;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentStartEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.ToolCallStartEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.ImageBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.harness.agent.HarnessAgent;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.example.scaffold.runtime.contract.AgentAttachment;
import org.example.scaffold.runtime.contract.AgentCommand;
import org.example.scaffold.runtime.contract.AgentRuntimeEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

/**
 * 默认运行时测试：覆盖事件顺序、正文累计、工具耗时、并发互斥、取消、错误兜底与资源释放。
 */
class DefaultAgentRuntimeTest {

    private AgentFactory agentFactory;
    private HarnessAgent agent;
    private DefaultAgentRuntime runtime;

    @BeforeEach
    void setUp() {
        agentFactory = mock(AgentFactory.class);
        agent = mock(HarnessAgent.class);
        runtime = new DefaultAgentRuntime(agentFactory, new AgentEventMapper());
    }

    @Test
    void shouldStreamMappedEventsAndAccumulateContent() {
        AgentCommand command = new AgentCommand("run-1", "s-1", "u-1", "你好", "trace-1");
        when(agentFactory.create(command)).thenReturn(agent);

        AgentStartEvent start = mock(AgentStartEvent.class);
        when(start.getSessionId()).thenReturn("s-1");
        TextBlockDeltaEvent first = delta("你");
        ToolCallStartEvent toolStart = toolStart("call-1", "now");
        ToolResultEndEvent toolEnd = toolEnd("call-1", "now");
        TextBlockDeltaEvent second = delta("好");
        AgentEndEvent end = mock(AgentEndEvent.class);
        when(end.getReplyId()).thenReturn("reply-1");
        when(agent.streamEvents(any(Msg.class), any(RuntimeContext.class)))
                .thenReturn(Flux.just(start, first, toolStart, toolEnd, second, end));

        List<AgentRuntimeEvent> events = runtime.stream(command).collectList().block();

        assertTrue(events != null && events.size() == 6);
        assertInstanceOf(AgentRuntimeEvent.Start.class, events.get(0));
        assertInstanceOf(AgentRuntimeEvent.Content.class, events.get(1));
        assertInstanceOf(AgentRuntimeEvent.ToolStart.class, events.get(2));
        AgentRuntimeEvent.ToolEnd mappedToolEnd = assertInstanceOf(AgentRuntimeEvent.ToolEnd.class, events.get(3));
        assertEquals("SUCCESS", mappedToolEnd.state());
        assertTrue(mappedToolEnd.durationMs() >= 0);
        AgentRuntimeEvent.End mappedEnd = assertInstanceOf(AgentRuntimeEvent.End.class, events.get(5));
        assertEquals("reply-1", mappedEnd.replyId());
        assertEquals("你好", mappedEnd.content());

        verify(agent).close();
        assertFalse(runtime.isRunning("run-1"));
    }

    @Test
    void shouldDrainMultipleTraceEventsBeforeSdkEvent() {
        // 回归：一次 SDK 事件前可能排出多条侧通道追踪事件，展开时必须逐条发出且保持顺序，
        // 不能因为单值 sink 限制而抛 "Cannot emit more than one data"。
        ReActTraceCollector collector = new ReActTraceCollector();
        DefaultAgentRuntime tracedRuntime =
                new DefaultAgentRuntime(agentFactory, new AgentEventMapper(), collector);
        AgentCommand command = new AgentCommand("run-3", "s-3", "u-1", "hi", null);
        when(agentFactory.create(command)).thenReturn(agent);
        TextBlockDeltaEvent onlyDelta = delta("好");
        when(agent.streamEvents(any(Msg.class), any(RuntimeContext.class)))
                .thenReturn(Flux.just(onlyDelta));

        collector.publish("run-3", new AgentRuntimeEvent.Prompt("run-3", "system_prompt", "系统提示词"));
        collector.publish("run-3", new AgentRuntimeEvent.Context("run-3", 1, List.of(), List.of("now")));

        List<AgentRuntimeEvent> events = tracedRuntime.stream(command).collectList().block();

        // SDK 未发 AgentEndEvent，因此末尾还会补一条合成终态事件。
        assertTrue(events != null && events.size() == 4);
        assertInstanceOf(AgentRuntimeEvent.Prompt.class, events.get(0));
        assertInstanceOf(AgentRuntimeEvent.Context.class, events.get(1));
        assertInstanceOf(AgentRuntimeEvent.Content.class, events.get(2));
        assertInstanceOf(AgentRuntimeEvent.End.class, events.get(3));
        // 追踪事件在终态前必须已排空，且 run 结束后侧通道被清理。
        assertTrue(collector.drain("run-3").isEmpty());
        verify(agent).close();
    }

    @Test
    void shouldEmitSyntheticEndWhenSdkDoesNotSendAgentEnd() {
        AgentCommand command = new AgentCommand("run-2", "s-2", "u-1", "hi", null);
        when(agentFactory.create(command)).thenReturn(agent);
        TextBlockDeltaEvent onlyDelta = delta("完成");
        when(agent.streamEvents(any(Msg.class), any(RuntimeContext.class)))
                .thenReturn(Flux.just(onlyDelta));

        List<AgentRuntimeEvent> events = runtime.stream(command).collectList().block();

        assertTrue(events != null && events.size() == 2);
        AgentRuntimeEvent.End end = assertInstanceOf(AgentRuntimeEvent.End.class, events.get(1));
        assertEquals("完成", end.content());
        verify(agent).close();
    }

    @Test
    void shouldRejectDuplicateRunAndBusySession() {
        AgentCommand first = new AgentCommand("run-1", "s-1", "u-1", "hi", null);
        when(agentFactory.create(first)).thenReturn(agent);
        Sinks.Many<AgentEvent> sink = Sinks.many().unicast().onBackpressureBuffer();
        when(agent.streamEvents(any(Msg.class), any(RuntimeContext.class))).thenReturn(sink.asFlux());

        Disposable subscription = runtime.stream(first).subscribe();
        assertTrue(runtime.isRunning("run-1"));

        List<AgentRuntimeEvent> duplicate = runtime.stream(first).collectList().block();
        AgentRuntimeEvent.Error duplicateError =
                assertInstanceOf(AgentRuntimeEvent.Error.class, duplicate.get(0));
        assertEquals("RUN_ALREADY_RUNNING", duplicateError.code());

        AgentCommand sameSession = new AgentCommand("run-2", "s-1", "u-1", "hi", null);
        List<AgentRuntimeEvent> busy = runtime.stream(sameSession).collectList().block();
        AgentRuntimeEvent.Error busyError = assertInstanceOf(AgentRuntimeEvent.Error.class, busy.get(0));
        assertEquals("SESSION_BUSY", busyError.code());

        sink.tryEmitComplete();
        subscription.dispose();
        verify(agent).close();
        assertFalse(runtime.isRunning("run-1"));
    }

    @Test
    void shouldInterruptAgentAndReportCancelledOnError() {
        AgentCommand command = new AgentCommand("run-1", "s-1", "u-1", "hi", null);
        when(agentFactory.create(command)).thenReturn(agent);
        Sinks.Many<AgentEvent> sink = Sinks.many().unicast().onBackpressureBuffer();
        when(agent.streamEvents(any(Msg.class), any(RuntimeContext.class))).thenReturn(sink.asFlux());

        List<AgentRuntimeEvent> collected = new CopyOnWriteArrayList<>();
        Disposable subscription = runtime.stream(command).subscribe(collected::add);

        assertTrue(runtime.cancel("run-1"));
        verify(agent).interrupt(any(RuntimeContext.class));
        assertFalse(runtime.cancel("missing-run"));

        sink.tryEmitError(new RuntimeException("interrupted"));
        subscription.dispose();

        AgentRuntimeEvent.Error error = collected.stream()
                .filter(AgentRuntimeEvent.Error.class::isInstance)
                .map(AgentRuntimeEvent.Error.class::cast)
                .findFirst()
                .orElseThrow();
        assertEquals("CANCELLED", error.code());
        verify(agent).close();
        assertFalse(runtime.isRunning("run-1"));
    }

    @Test
    void shouldConvertExecutionErrorToSafeEvent() {
        AgentCommand command = new AgentCommand("run-1", "s-1", "u-1", "hi", null);
        when(agentFactory.create(command)).thenReturn(agent);
        when(agent.streamEvents(any(Msg.class), any(RuntimeContext.class)))
                .thenReturn(Flux.error(new IllegalStateException("内部错误详情")));

        List<AgentRuntimeEvent> events = runtime.stream(command).collectList().block();

        AgentRuntimeEvent.Error error = assertInstanceOf(AgentRuntimeEvent.Error.class, events.get(0));
        assertEquals("RUNTIME_ERROR", error.code());
        assertEquals("Agent 执行失败", error.message());
        verify(agent).close();
    }

    @Test
    void shouldReportInitFailureWithoutLeakingRunSlot() {
        AgentCommand command = new AgentCommand("run-1", "s-1", "u-1", "hi", null);
        when(agentFactory.create(command)).thenThrow(new IllegalStateException("init fail"));

        List<AgentRuntimeEvent> events = runtime.stream(command).collectList().block();

        AgentRuntimeEvent.Error error = assertInstanceOf(AgentRuntimeEvent.Error.class, events.get(0));
        assertEquals("RUNTIME_INIT_FAILED", error.code());
        assertFalse(runtime.isRunning("run-1"));
    }

    @Test
    void shouldBuildPlainTextInputWhenNoAttachments() {
        Msg input = DefaultAgentRuntime.buildInputMessage(
                new AgentCommand("run-9", "s-9", "u-1", "你好", null));

        assertEquals(1, input.getContent().size());
        assertInstanceOf(TextBlock.class, input.getContent().get(0));
    }

    @Test
    void shouldBuildMultimodalInputWithImageAndText() {
        AgentCommand command = new AgentCommand(
                "run-10",
                "s-10",
                "u-1",
                "（附件）",
                null,
                List.of(
                        new AgentAttachment("a.png", "image/png", "AQID", null),
                        new AgentAttachment("b.md", "text/markdown", null, "【附件：b.md】\n内容")));

        Msg input = DefaultAgentRuntime.buildInputMessage(command);
        List<ContentBlock> blocks = input.getContent();

        assertEquals(3, blocks.size());
        assertInstanceOf(TextBlock.class, blocks.get(0));
        assertInstanceOf(ImageBlock.class, blocks.get(1));
        assertInstanceOf(TextBlock.class, blocks.get(2));
    }

    private static TextBlockDeltaEvent delta(String text) {
        TextBlockDeltaEvent event = mock(TextBlockDeltaEvent.class);
        when(event.getDelta()).thenReturn(text);
        return event;
    }

    private static ToolCallStartEvent toolStart(String callId, String name) {
        ToolCallStartEvent event = mock(ToolCallStartEvent.class);
        when(event.getToolCallId()).thenReturn(callId);
        when(event.getToolCallName()).thenReturn(name);
        return event;
    }

    private static ToolResultEndEvent toolEnd(String callId, String name) {
        ToolResultEndEvent event = mock(ToolResultEndEvent.class);
        when(event.getToolCallId()).thenReturn(callId);
        when(event.getToolCallName()).thenReturn(name);
        when(event.getState()).thenReturn(ToolResultState.SUCCESS);
        return event;
    }
}
