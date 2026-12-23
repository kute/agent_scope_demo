package org.example.scaffold.rag;

import io.agentscope.core.rag.Knowledge;
import io.agentscope.core.rag.integration.bailian.BailianConfig;
import io.agentscope.core.rag.integration.bailian.BailianKnowledge;
import org.example.scaffold.properties.RagProperties;
import org.springframework.stereotype.Component;

/**
 * 阿里云百炼知识库提供方：复用官方 {@link BailianKnowledge}，按配置透传检索参数。
 */
@Component
public class BailianKnowledgeProvider implements KnowledgeProvider {

    @Override
    public String name() {
        return "bailian";
    }

    @Override
    public Knowledge build(RagProperties properties) {
        RagProperties.Bailian bailian = properties.getBailian();
        require(bailian.getAccessKeyId(), "demo.agent.rag.bailian.access-key-id");
        require(bailian.getAccessKeySecret(), "demo.agent.rag.bailian.access-key-secret");
        require(bailian.getWorkspaceId(), "demo.agent.rag.bailian.workspace-id");
        require(bailian.getIndexId(), "demo.agent.rag.bailian.index-id");
        BailianConfig.Builder builder = BailianConfig.builder()
                .accessKeyId(bailian.getAccessKeyId())
                .accessKeySecret(bailian.getAccessKeySecret())
                .workspaceId(bailian.getWorkspaceId())
                .indexId(bailian.getIndexId())
                .denseSimilarityTopK(bailian.getDenseSimilarityTopK())
                .sparseSimilarityTopK(bailian.getSparseSimilarityTopK())
                .enableReranking(bailian.isEnableReranking())
                .enableRewrite(bailian.isEnableRewrite());
        if (bailian.getEndpoint() != null && !bailian.getEndpoint().isBlank()) {
            builder.endpoint(bailian.getEndpoint());
        }
        return BailianKnowledge.builder()
                .config(builder.build())
                .indexId(bailian.getIndexId())
                .build();
    }

    private static void require(String value, String key) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("启用 bailian RAG 时必须配置 " + key);
        }
    }
}
