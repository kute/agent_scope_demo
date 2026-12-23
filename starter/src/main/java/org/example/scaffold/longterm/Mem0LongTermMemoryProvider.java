package org.example.scaffold.longterm;

import io.agentscope.core.memory.LongTermMemory;
import io.agentscope.core.memory.mem0.Mem0ApiType;
import io.agentscope.core.memory.mem0.Mem0LongTermMemory;
import java.util.LinkedHashMap;
import java.util.Map;
import org.example.scaffold.properties.LongTermMemoryProperties;

/**
 * Mem0 长期记忆提供方：按 userId 构建并缓存 {@link Mem0LongTermMemory}，缓存数量有界。
 */
public class Mem0LongTermMemoryProvider implements LongTermMemoryProvider {

    private final LongTermMemoryProperties properties;
    private final Map<String, LongTermMemory> cache;

    /**
     * 创建 Mem0 提供方并校验必填配置。
     *
     * @param properties 长期记忆配置
     */
    public Mem0LongTermMemoryProvider(LongTermMemoryProperties properties) {
        this.properties = properties;
        validate(properties);
        int max = Math.max(1, properties.getMaxUserInstances());
        this.cache = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, LongTermMemory> eldest) {
                return size() > max;
            }
        };
    }

    @Override
    public synchronized LongTermMemory forUser(String userId) {
        String key = userId == null || userId.isBlank() ? "anonymous" : userId;
        return cache.computeIfAbsent(key, this::build);
    }

    private LongTermMemory build(String userId) {
        Mem0ApiType apiType = "self-hosted".equalsIgnoreCase(properties.getApiType())
                ? Mem0ApiType.SELF_HOSTED
                : Mem0ApiType.PLATFORM;
        return Mem0LongTermMemory.builder()
                .agentName(properties.getAgentName())
                .userId(userId)
                .apiBaseUrl(properties.getApiBaseUrl())
                .apiKey(properties.getApiKey())
                .timeout(properties.getTimeout())
                .apiType(apiType)
                .metadata(properties.getMetadata())
                .build();
    }

    private static void validate(LongTermMemoryProperties properties) {
        if (properties.getApiBaseUrl() == null || properties.getApiBaseUrl().isBlank()) {
            throw new IllegalStateException(
                    "启用 Mem0 长期记忆时必须配置 demo.agent.long-term-memory.api-base-url");
        }
        if ("platform".equalsIgnoreCase(properties.getApiType())
                && (properties.getApiKey() == null || properties.getApiKey().isBlank())) {
            throw new IllegalStateException(
                    "使用 Mem0 platform 时必须配置 demo.agent.long-term-memory.api-key");
        }
    }

    /** 当前缓存的用户实例数（测试用）。 */
    synchronized int cachedUsers() {
        return cache.size();
    }
}
