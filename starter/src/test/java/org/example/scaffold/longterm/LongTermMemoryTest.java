package org.example.scaffold.longterm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.memory.LongTermMemory;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.middleware.AgentInput;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.example.scaffold.properties.LongTermMemoryProperties;
import org.junit.jupiter.api.Test;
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

        LongTermMemory first = provider.forUser("u-1");
        assertSame(first, provider.forUser("u-1"));
        provider.forUser("u-2");
        provider.forUser("u-3");

        assertEquals(2, provider.cachedUsers());
    }

    @Test
    void shouldInjectMemoryAndRecordConversation() {
        List<Msg> recorded = new ArrayList<>();
        LongTermMemory memory = new LongTermMemory() {
            @Override
            public Mono<Void> record(List<Msg> msgs) {
                recorded.addAll(msgs);
                return Mono.empty();
            }

            @Override
            public Mono<String> retrieve(Msg query) {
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
        assertEquals("你好", recorded.get(0).getTextContent());
        assertEquals("你好，我是助手", recorded.get(1).getTextContent());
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
