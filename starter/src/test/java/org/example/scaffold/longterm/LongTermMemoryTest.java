package org.example.scaffold.longterm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.memory.mem0.Mem0AddRequest;
import io.agentscope.core.memory.mem0.Mem0AddResponse;
import io.agentscope.core.memory.mem0.Mem0Client;
import io.agentscope.core.memory.mem0.Mem0SearchRequest;
import io.agentscope.core.memory.mem0.Mem0SearchResponse;
import io.agentscope.core.memory.mem0.Mem0SearchResult;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.middleware.AgentInput;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.example.scaffold.properties.LongTermMemoryProperties;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** 长期记忆测试：Mem0 配置校验/有界缓存，以及中间件的检索注入与异步记录。 */
class LongTermMemoryTest {

    @Test
    void shouldValidateMem0Configuration() {
        LongTermMemoryProperties missingUrl = new LongTermMemoryProperties();
        missingUrl.setApiBaseUrl(" ");
        assertThrows(IllegalStateException.class, () -> new Mem0LongTermMemoryProvider(missingUrl));

        LongTermMemoryProperties platformNoKey = new LongTermMemoryProperties();
        platformNoKey.setApiBaseUrl("http://localhost:8000");
        platformNoKey.setApiType("platform");
        assertThrows(IllegalStateException.class, () -> new Mem0LongTermMemoryProvider(platformNoKey));
    }

    @Test
    void shouldCacheInstancesPerUserWithBound() {
        LongTermMemoryProperties properties = new LongTermMemoryProperties();
        properties.setApiBaseUrl("http://localhost:8000");
        properties.setApiType("self-hosted");
        properties.setMaxUserInstances(2);
        Mem0LongTermMemoryProvider provider = new Mem0LongTermMemoryProvider(properties);

        LongTermMemoryStore first = provider.forUser("u-1");
        assertSame(first, provider.forUser("u-1"));
        provider.forUser("u-2");
        provider.forUser("u-3");

        assertEquals(2, provider.cachedUsers());
    }

    @Test
    void shouldRetrieveAndRecordThroughMem0Client() {
        Mem0Client client = mock(Mem0Client.class);
        Mem0SearchResult first = new Mem0SearchResult();
        first.setMemory("用户偏好中文回答");
        Mem0SearchResult second = new Mem0SearchResult();
        second.setMemory("用户常用 Java");
        Mem0SearchResponse response = new Mem0SearchResponse();
        response.setResults(List.of(first, second));
        when(client.search(any(Mem0SearchRequest.class))).thenReturn(Mono.just(response));
        when(client.add(any(Mem0AddRequest.class))).thenReturn(Mono.just(new Mem0AddResponse()));
        Mem0LongTermMemoryStore store =
                new Mem0LongTermMemoryStore(client, "u-1", "score-demo-agent", Map.of("tenant", "t1"));

        assertEquals("用户偏好中文回答\n用户常用 Java", store.retrieve("你好").block());
        store.record("你好", "你好，我是助手").block();

        ArgumentCaptor<Mem0SearchRequest> searchCaptor = ArgumentCaptor.forClass(Mem0SearchRequest.class);
        verify(client).search(searchCaptor.capture());
        assertEquals("你好", searchCaptor.getValue().getQuery());
        assertEquals("u-1", searchCaptor.getValue().getUserId());
        assertEquals("score-demo-agent", searchCaptor.getValue().getFilters().get("agent_id"));
        assertEquals("t1", searchCaptor.getValue().getFilters().get("tenant"));

        ArgumentCaptor<Mem0AddRequest> addCaptor = ArgumentCaptor.forClass(Mem0AddRequest.class);
        verify(client).add(addCaptor.capture());
        Mem0AddRequest addRequest = addCaptor.getValue();
        assertEquals("u-1", addRequest.getUserId());
        assertEquals("score-demo-agent", addRequest.getAgentId());
        assertEquals("t1", addRequest.getMetadata().get("tenant"));
        assertEquals(2, addRequest.getMessages().size());
        assertEquals("user", addRequest.getMessages().get(0).getRole());
        assertEquals("你好", addRequest.getMessages().get(0).getContent());
        assertEquals("assistant", addRequest.getMessages().get(1).getRole());
        assertEquals("你好，我是助手", addRequest.getMessages().get(1).getContent());
    }

    @Test
    void shouldInjectMemoryAndRecordConversation() {
        List<String> recorded = new ArrayList<>();
        LongTermMemoryStore memory = new LongTermMemoryStore() {
            @Override
            public Mono<Void> record(String userText, String assistantReply) {
                recorded.add(userText);
                recorded.add(assistantReply);
                return Mono.empty();
            }

            @Override
            public Mono<String> retrieve(String query) {
                return Mono.just("用户偏好中文回答");
            }
        };
        LongTermMemoryProperties properties = new LongTermMemoryProperties();
        properties.setAsyncRecord(false);
        LongTermMemoryMiddleware middleware =
                new LongTermMemoryMiddleware(user -> memory, properties);
        AtomicReference<AgentInput> captured = new AtomicReference<>();
        Msg user = Msg.builder().role(MsgRole.USER).textContent("你好").build();
        RuntimeContext context = RuntimeContext.builder().userId("u-1").build();
        TextBlockDeltaEvent delta = mock(TextBlockDeltaEvent.class);
        when(delta.getDelta()).thenReturn("你好，我是助手");

        List<AgentEvent> events = middleware
                .onAgent(null, context, new AgentInput(List.of(user)), input -> {
                    captured.set(input);
                    return Flux.just(delta);
                })
                .collectList()
                .block();

        assertEquals(1, events.size());
        assertEquals(2, captured.get().msgs().size());
        assertTrue(captured.get().msgs().get(0).getTextContent().contains("用户偏好中文回答"));
        assertEquals(2, recorded.size());
        assertEquals("你好", recorded.get(0));
        assertEquals("你好，我是助手", recorded.get(1));
    }

    @Test
    void shouldSkipWhenUserIdMissing() {
        LongTermMemoryProperties properties = new LongTermMemoryProperties();
        LongTermMemoryMiddleware middleware =
                new LongTermMemoryMiddleware(user -> null, properties);
        AtomicReference<AgentInput> captured = new AtomicReference<>();
        Msg user = Msg.builder().role(MsgRole.USER).textContent("你好").build();
        middleware.onAgent(null, RuntimeContext.empty(), new AgentInput(List.of(user)), input -> {
            captured.set(input);
            return Flux.empty();
        }).collectList().block();
        assertEquals(1, captured.get().msgs().size());
    }
}
