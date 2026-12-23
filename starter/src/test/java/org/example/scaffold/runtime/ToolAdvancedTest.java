package org.example.scaffold.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import io.agentscope.core.event.RequireExternalExecutionEvent;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolCallState;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.Model;
import io.agentscope.core.state.AgentState;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.core.state.InMemoryAgentStateStore;
import io.agentscope.core.tool.SchemaOnlyTool;
import io.agentscope.core.tool.ToolMergeMode;
import io.agentscope.core.tool.ToolRequestConfig;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.harness.agent.HarnessAgent;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.example.scaffold.component.compaction.CompactionConfiguration;
import org.example.scaffold.component.tools.ExternalExecutionTool;
import org.example.scaffold.properties.AgentProperties;
import org.example.scaffold.properties.CompactionProperties;
import org.example.scaffold.properties.ToolGroupProperties;
import org.example.scaffold.runtime.contract.AgentCommand;
import org.example.scaffold.runtime.contract.AgentExternalExecutionResult;
import org.example.scaffold.runtime.contract.AgentRequestTool;
import org.example.scaffold.runtime.contract.AgentRuntimeEvent;
import org.example.scaffold.runtime.contract.RequestToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;
import reactor.core.publisher.Flux;

/** 工具高级能力测试：请求级工具、外部执行暂停/恢复、工具组与事件映射。 */
class ToolAdvancedTest {

    private static final String USER_ID = "u-1";
    private static final String SESSION_ID = "s-1";

    @Test
    void shouldResolveRequestToolsFromCommandAndProviders() {
        AgentCommand command = new AgentCommand(
                "run-1", SESSION_ID, USER_ID, "hi", null,
                List.of(), List.of(),
                List.of(new AgentRequestTool("cmd_tool", "命令工具", Map.of("type", "object"))),
                List.of());
        RequestToolProvider provider = cmd -> new ToolRequestConfig(
                Map.of("provider_tool", new SchemaOnlyTool("provider_tool", "提供方工具", Map.of())),
                ToolMergeMode.MERGE_EXTERNAL_PRIORITY);

        ToolRequestConfig config = RequestToolConfigFactory.resolve(command, List.of(provider));

        assertEquals(2, config.externalTools().size());
        assertTrue(config.externalTools().containsKey("cmd_tool"));
        assertTrue(config.externalTools().containsKey("provider_tool"));
        assertEquals(ToolMergeMode.AGENT_ONLY, ToolRequestConfig.NONE.mergeMode());
    }

    @Test
    void shouldSuspendExternalExecutionTool() {
        ExternalExecutionTool tool = new ExternalExecutionTool();
        assertTrue(tool.isExternalTool());
        ToolUseBlock block = new ToolUseBlock(
                "call-1", tool.getName(), Map.of("payload", "x"), null, null, ToolCallState.ALLOWED);
        io.agentscope.core.tool.ToolCallParam param = mock(io.agentscope.core.tool.ToolCallParam.class);
        when(param.getToolUseBlock()).thenReturn(block);

        ToolResultBlock result = tool.callAsync(param).block();

        assertTrue(result != null && result.isSuspended());
        assertEquals("call-1", result.getId());
    }

    @Test
    void shouldDetectPendingExternalExecutionFromState() {
        AgentStateStore store = mock(AgentStateStore.class);
        ToolUseBlock call = externalCall("call-1", "external_sync");
        Msg assistant = suspendedAssistant("reply-1", call);
        AgentState state = AgentState.builder()
                .sessionId(SESSION_ID)
                .userId(USER_ID)
                .context(List.of(assistant))
                .build();
        when(store.get(eq(USER_ID), eq(SESSION_ID), eq("agent_state"), eq(AgentState.class)))
                .thenReturn(Optional.of(state));

        PendingExternalExecutionService.Snapshot snapshot =
                new PendingExternalExecutionService(store).pending(USER_ID, SESSION_ID);

        assertEquals("reply-1", snapshot.replyId());
        assertTrue(snapshot.hasPending());
        assertEquals(1, snapshot.calls().size());
        assertEquals("call-1", snapshot.calls().get(0).getId());
    }

    @Test
    void shouldEmitExternalRequiredWithoutCreatingAgent() {
        AgentStateStore store = mock(AgentStateStore.class);
        ToolUseBlock call = externalCall("call-1", "external_sync");
        Msg assistant = suspendedAssistant("reply-1", call);
        AgentState state = AgentState.builder()
                .sessionId(SESSION_ID).userId(USER_ID).context(List.of(assistant)).build();
        when(store.get(eq(USER_ID), eq(SESSION_ID), eq("agent_state"), eq(AgentState.class)))
                .thenReturn(Optional.of(state));
        AgentFactory factory = mock(AgentFactory.class);
        DefaultAgentRuntime runtime = new DefaultAgentRuntime(
                factory,
                new AgentEventMapper(),
                new ReActTraceCollector(),
                new PendingConfirmationService(store),
                new PendingExternalExecutionService(store),
                List.of());

        List<AgentRuntimeEvent> events = runtime.stream(
                new AgentCommand("run-1", SESSION_ID, USER_ID, "继续", null)).collectList().block();

        AgentRuntimeEvent.ExternalExecutionRequired required =
                assertInstanceOf(AgentRuntimeEvent.ExternalExecutionRequired.class, events.get(0));
        assertEquals("reply-1", required.replyId());
        assertEquals("call-1", required.pending().get(0).toolCallId());
        AgentRuntimeEvent.Error error =
                assertInstanceOf(AgentRuntimeEvent.Error.class, events.get(1));
        assertEquals("EXTERNAL_EXECUTION_REQUIRED", error.code());
        verify(factory, never()).create(any());
    }

    @Test
    void shouldResumeAndPassToolResultBlocksToAgent() {
        AgentStateStore store = mock(AgentStateStore.class);
        ToolUseBlock call = externalCall("call-1", "external_sync");
        Msg assistant = suspendedAssistant("reply-1", call);
        AgentState state = AgentState.builder()
                .sessionId(SESSION_ID).userId(USER_ID).context(List.of(assistant)).build();
        when(store.get(eq(USER_ID), eq(SESSION_ID), eq("agent_state"), eq(AgentState.class)))
                .thenReturn(Optional.of(state));
        AgentFactory factory = mock(AgentFactory.class);
        HarnessAgent agent = mock(HarnessAgent.class);
        when(factory.create(any())).thenReturn(agent);
        AgentEndEvent end = mock(AgentEndEvent.class);
        when(end.getReplyId()).thenReturn("reply-2");
        when(agent.streamEvents(any(Msg.class), any(RuntimeContext.class)))
                .thenReturn(Flux.just(end));
        DefaultAgentRuntime runtime = new DefaultAgentRuntime(
                factory,
                new AgentEventMapper(),
                new ReActTraceCollector(),
                new PendingConfirmationService(store),
                new PendingExternalExecutionService(store),
                List.of());
        AgentCommand command = new AgentCommand(
                "run-2", SESSION_ID, USER_ID, "已提交外部执行结果", null,
                List.of(), List.of(), List.of(),
                List.of(new AgentExternalExecutionResult("call-1", null, "外部结果", true)));

        runtime.stream(command).collectList().block();

        org.mockito.ArgumentCaptor<Msg> captor = org.mockito.ArgumentCaptor.forClass(Msg.class);
        verify(agent).streamEvents(captor.capture(), any(RuntimeContext.class));
        Msg input = captor.getValue();
        List<ToolResultBlock> results = input.getContentBlocks(ToolResultBlock.class);
        assertEquals(1, results.size());
        assertEquals("call-1", results.get(0).getId());
        assertEquals("external_sync", results.get(0).getName());
        assertEquals(io.agentscope.core.message.ToolResultState.SUCCESS, results.get(0).getState());
        assertEquals("reply-1", input.getMetadata().get(Msg.METADATA_EXTERNAL_EXECUTION_REQUEST_REPLY_ID));
    }

    @Test
    void shouldRejectInvalidExternalResults() {
        ToolUseBlock call = externalCall("call-1", "external_sync");
        Msg assistant = suspendedAssistant("reply-1", call);
        PendingExternalExecutionService.Snapshot snapshot = new PendingExternalExecutionService.Snapshot(
                "reply-1", List.of(call));
        AgentCommand duplicate = new AgentCommand(
                "run-1", SESSION_ID, USER_ID, "x", null, List.of(), List.of(), List.of(),
                List.of(new AgentExternalExecutionResult("call-1", null, "a", true),
                        new AgentExternalExecutionResult("call-1", null, "b", true)));
        assertThrows(IllegalArgumentException.class,
                () -> DefaultAgentRuntime.buildExternalExecutionMessage(duplicate, snapshot));
        AgentCommand unknown = new AgentCommand(
                "run-1", SESSION_ID, USER_ID, "x", null, List.of(), List.of(), List.of(),
                List.of(new AgentExternalExecutionResult("call-x", null, "a", true)));
        assertThrows(IllegalArgumentException.class,
                () -> DefaultAgentRuntime.buildExternalExecutionMessage(unknown, snapshot));
        AgentCommand incomplete = new AgentCommand(
                "run-1", SESSION_ID, USER_ID, "x", null, List.of(), List.of(), List.of(),
                List.of());
        assertThrows(IllegalArgumentException.class,
                () -> DefaultAgentRuntime.buildExternalExecutionMessage(incomplete, snapshot));
        assertTrue(assistant.getContent().stream().anyMatch(ToolResultBlock.class::isInstance));
    }

    @Test
    void shouldMapRequireExternalExecutionEvent() {
        ToolUseBlock call = externalCall("call-1", "external_sync");
        RequireExternalExecutionEvent event = new RequireExternalExecutionEvent("reply-1", List.of(call));

        AgentRuntimeEvent mapped = new AgentEventMapper()
                .map(new AgentCommand("run-1", SESSION_ID, USER_ID, "hi", null), event)
                .orElseThrow();

        AgentRuntimeEvent.ExternalExecutionRequired required =
                assertInstanceOf(AgentRuntimeEvent.ExternalExecutionRequired.class, mapped);
        assertEquals("reply-1", required.replyId());
        assertEquals("call-1", required.pending().get(0).toolCallId());
    }

    @Test
    void shouldValidateToolGroupConfig() {
        ToolGroupProperties properties = new ToolGroupProperties();
        ToolGroupProperties.Group basic = new ToolGroupProperties.Group();
        basic.setName("basic");
        properties.setGroups(List.of(basic));
        AgentFactory factory = new AgentFactory(
                new AgentProperties(),
                new CompactionConfiguration(new CompactionProperties()),
                mock(Model.class),
                new InMemoryAgentStateStore(),
                mock(ObjectProvider.class),
                List.of(),
                List.of(),
                List.of());
        assertThrows(IllegalArgumentException.class, () -> factory.setToolGroupProperties(properties));

        ToolGroupProperties duplicate = new ToolGroupProperties();
        ToolGroupProperties.Group g1 = new ToolGroupProperties.Group();
        g1.setName("g");
        ToolGroupProperties.Group g2 = new ToolGroupProperties.Group();
        g2.setName("g");
        duplicate.setGroups(List.of(g1, g2));
        assertThrows(IllegalArgumentException.class, () -> factory.setToolGroupProperties(duplicate));
    }

    private static ToolUseBlock externalCall(String id, String name) {
        return new ToolUseBlock(id, name, Map.of("payload", "x"), null, null, ToolCallState.ALLOWED);
    }

    private static Msg suspendedAssistant(String replyId, ToolUseBlock call) {
        Map<String, Object> metadata = new HashMap<>();
        metadata.put(Msg.METADATA_EXTERNAL_EXECUTION_REQUEST_REPLY_ID, replyId);
        return Msg.builder()
                .role(MsgRole.ASSISTANT)
                .name("agent")
                .content(List.of(call, ToolResultBlock.suspended(call)))
                .metadata(metadata)
                .build();
    }
}
