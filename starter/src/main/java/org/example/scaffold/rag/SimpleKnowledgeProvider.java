package org.example.scaffold.rag;

import io.agentscope.core.embedding.EmbeddingModel;
import io.agentscope.core.embedding.dashscope.DashScopeTextEmbedding;
import io.agentscope.core.embedding.openai.OpenAITextEmbedding;
import io.agentscope.core.rag.Knowledge;
import io.agentscope.core.rag.knowledge.SimpleKnowledge;
import io.agentscope.core.rag.store.InMemoryStore;
import org.example.scaffold.properties.RagProperties;
import org.springframework.stereotype.Component;

/**
 * SimpleKnowledge 提供方：内存向量库 + DashScope / OpenAI Embedding，适合本地示例与轻量场景。
 */
@Component
public class SimpleKnowledgeProvider implements KnowledgeProvider {

    @Override
    public String name() {
        return "simple";
    }

    @Override
    public Knowledge build(RagProperties properties) {
        RagProperties.Simple simple = properties.getSimple();
        if (simple == null || simple.getApiKey() == null || simple.getApiKey().isBlank()) {
            throw new IllegalStateException(
                    "启用 simple RAG 时必须配置 demo.agent.rag.simple.api-key（或环境变量）");
        }
        EmbeddingModel embeddingModel = buildEmbedding(simple);
        return SimpleKnowledge.builder()
                .embeddingModel(embeddingModel)
                .embeddingStore(InMemoryStore.builder()
                        .dimensions(simple.getDimensions())
                        .build())
                .build();
    }

    private EmbeddingModel buildEmbedding(RagProperties.Simple simple) {
        String provider = simple.getEmbeddingProvider() == null
                ? "dashscope"
                : simple.getEmbeddingProvider().trim().toLowerCase(java.util.Locale.ROOT);
        if ("openai".equals(provider)) {
            OpenAITextEmbedding.Builder builder = OpenAITextEmbedding.builder()
                    .apiKey(simple.getApiKey())
                    .modelName(simple.getEmbeddingModel())
                    .dimensions(simple.getDimensions());
            if (simple.getBaseUrl() != null && !simple.getBaseUrl().isBlank()) {
                builder.baseUrl(simple.getBaseUrl());
            }
            return builder.build();
        }
        DashScopeTextEmbedding.Builder builder = DashScopeTextEmbedding.builder()
                .apiKey(simple.getApiKey())
                .modelName(simple.getEmbeddingModel())
                .dimensions(simple.getDimensions());
        if (simple.getBaseUrl() != null && !simple.getBaseUrl().isBlank()) {
            builder.baseUrl(simple.getBaseUrl());
        }
        return builder.build();
    }
}
