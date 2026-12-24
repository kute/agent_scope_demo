package org.example.scaffold.longterm;

import io.agentscope.core.memory.mem0.Mem0AddRequest;
import io.agentscope.core.memory.mem0.Mem0Client;
import io.agentscope.core.memory.mem0.Mem0Message;
import io.agentscope.core.memory.mem0.Mem0SearchRequest;
import io.agentscope.core.memory.mem0.Mem0SearchResponse;
import io.agentscope.core.memory.mem0.Mem0SearchResult;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import reactor.core.publisher.Mono;

/**
 * 基于 {@link Mem0Client} 的应用层长期记忆存储：按 userId 检索并记录对话。
 */
public class Mem0LongTermMemoryStore implements LongTermMemoryStore {

    private static final int DEFAULT_TOP_K = 5;

    private final Mem0Client client;
    private final String userId;
    private final String agentName;
    private final Map<String, Object> metadata;

    /**
     * 创建 Mem0 长期记忆存储。
     *
     * @param client    Mem0 客户端
     * @param userId    用户标识
     * @param agentName Agent 级记忆标识
     * @param metadata  附加元数据过滤条件
     */
    public Mem0LongTermMemoryStore(
            Mem0Client client, String userId, String agentName, Map<String, Object> metadata) {
        this.client = client;
        this.userId = userId;
        this.agentName = agentName;
        this.metadata = metadata == null || metadata.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(metadata));
    }

    @Override
    public Mono<String> retrieve(String query) {
        if (query == null || query.isBlank()) {
            return Mono.just("");
        }
        Mem0SearchRequest.Builder builder = Mem0SearchRequest.builder()
                .query(query)
                .userId(userId)
                .agentId(agentName)
                .topK(DEFAULT_TOP_K);
        if (!metadata.isEmpty()) {
            builder.getFilters().putAll(metadata);
        }
        return client.search(builder.build())
                .map(Mem0LongTermMemoryStore::joinMemories)
                .defaultIfEmpty("");
    }

    @Override
    public Mono<Void> record(String userText, String assistantReply) {
        if (userText == null || userText.isBlank()
                || assistantReply == null || assistantReply.isBlank()) {
            return Mono.empty();
        }
        List<Mem0Message> messages = List.of(
                new Mem0Message("user", userText),
                new Mem0Message("assistant", assistantReply));
        Mem0AddRequest request = Mem0AddRequest.builder()
                .messages(messages)
                .userId(userId)
                .agentId(agentName)
                .metadata(metadata)
                .infer(true)
                .build();
        return client.add(request).then();
    }

    private static String joinMemories(Mem0SearchResponse response) {
        if (response == null || response.getResults() == null || response.getResults().isEmpty()) {
            return "";
        }
        return response.getResults().stream()
                .filter(Objects::nonNull)
                .map(Mem0SearchResult::getMemory)
                .filter(memory -> memory != null && !memory.isBlank())
                .collect(Collectors.joining("\n"));
    }
}
