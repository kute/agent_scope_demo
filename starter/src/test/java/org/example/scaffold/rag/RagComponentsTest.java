package org.example.scaffold.rag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.rag.Knowledge;
import io.agentscope.core.rag.model.Document;
import io.agentscope.core.rag.model.DocumentMetadata;
import io.agentscope.core.rag.model.RetrieveConfig;
import io.agentscope.core.tool.Toolkit;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.example.scaffold.properties.RagProperties;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** RAG 组件测试：自动检索上下文注入、失败降级、工具注册与文档切分。 */
class RagComponentsTest {

    private static Knowledge knowledge(List<Document> docs) {
        return new Knowledge() {
            @Override
            public Mono<Void> addDocuments(List<Document> documents) {
                return Mono.empty();
            }

            @Override
            public Mono<List<Document>> retrieve(String query, RetrieveConfig config) {
                return Mono.just(docs);
            }
        };
    }

    private static Document doc(String id, String text) {
        return new Document(DocumentMetadata.builder()
                .content(TextBlock.builder().text(text).build())
                .docId(id)
                .chunkId(id + "#0")
                .payload(Map.of("source", id))
                .build());
    }

    @Test
    void shouldInjectRetrievedContextBeforeApplyNext() {
        RagProperties properties = new RagProperties();
        RagAutoRetrieveMiddleware middleware =
                new RagAutoRetrieveMiddleware(knowledge(List.of(doc("a.md", "知识片段"))), properties);
        AtomicReference<AgentInput> captured = new AtomicReference<>();
        Msg user = Msg.builder().role(MsgRole.USER).textContent("问题").build();

        List<AgentEvent> events = middleware
                .onAgent(null, null, new AgentInput(List.of(user)), input -> {
                    captured.set(input);
                    return Flux.empty();
                })
                .collectList()
                .block();

        assertTrue(events != null && events.isEmpty());
        assertNotNull(captured.get());
        List<Msg> messages = captured.get().msgs();
        assertEquals(2, messages.size());
        assertEquals(MsgRole.SYSTEM, messages.get(0).getRole());
        assertTrue(messages.get(0).getTextContent().contains("知识片段"));
        assertEquals("问题", messages.get(1).getTextContent());
    }

    @Test
    void shouldFallbackToOriginalInputWhenRetrieveFails() {
        Knowledge failing = new Knowledge() {
            @Override
            public Mono<Void> addDocuments(List<Document> documents) {
                return Mono.empty();
            }

            @Override
            public Mono<List<Document>> retrieve(String query, RetrieveConfig config) {
                return Mono.error(new IllegalStateException("boom"));
            }
        };
        RagAutoRetrieveMiddleware middleware =
                new RagAutoRetrieveMiddleware(failing, new RagProperties());
        AtomicReference<AgentInput> captured = new AtomicReference<>();
        Msg user = Msg.builder().role(MsgRole.USER).textContent("问题").build();

        middleware.onAgent(null, null, new AgentInput(List.of(user)), input -> {
            captured.set(input);
            return Flux.empty();
        }).collectList().block();

        assertEquals(1, captured.get().msgs().size());
        assertEquals("问题", captured.get().msgs().get(0).getTextContent());
    }

    @Test
    void shouldNotRetryDownstreamWhenAgentFails() {
        RagAutoRetrieveMiddleware middleware =
                new RagAutoRetrieveMiddleware(knowledge(List.of(doc("a.md", "知识片段"))), new RagProperties());
        AtomicInteger calls = new AtomicInteger();
        Msg user = Msg.builder().role(MsgRole.USER).textContent("问题").build();

        assertThrows(RuntimeException.class, () -> middleware
                .onAgent(null, null, new AgentInput(List.of(user)), input -> {
                    calls.incrementAndGet();
                    return Flux.error(new IllegalStateException("下游失败"));
                })
                .collectList()
                .block());

        assertEquals(1, calls.get());
    }

    @Test
    void shouldRegisterKnowledgeTool() {
        RagToolExtension extension = new RagToolExtension(
                knowledge(List.of()), new RagProperties());
        Toolkit toolkit = new Toolkit();
        extension.register(toolkit);
        assertTrue(toolkit.getToolNames().stream()
                .anyMatch(name -> name.toLowerCase().contains("knowledge")));
    }

    @Test
    void shouldValidateProviderCredentials() {
        RagProperties simple = new RagProperties();
        assertThrows(IllegalStateException.class, () -> new SimpleKnowledgeProvider().build(simple));

        RagProperties bailian = new RagProperties();
        assertThrows(IllegalStateException.class, () -> new BailianKnowledgeProvider().build(bailian));
    }

    @Test
    void shouldSplitTextWithOverlap() {
        List<String> chunks = RagIngestRunner.split("abcdefghij", 4, 1);
        assertEquals(3, chunks.size());
        assertEquals("abcd", chunks.get(0));
        assertEquals("defg", chunks.get(1));
        assertTrue(RagIngestRunner.split("  ", 10, 0).isEmpty());
    }
}
