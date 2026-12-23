package org.example.scaffold.rag;

import io.agentscope.core.rag.Knowledge;
import io.agentscope.core.rag.KnowledgeRetrievalTools;
import io.agentscope.core.rag.model.RetrieveConfig;
import io.agentscope.core.tool.Toolkit;
import org.example.scaffold.properties.RagProperties;
import org.example.scaffold.runtime.contract.ToolExtension;

/**
 * RAG 工具扩展：按 {@code mode=tool} 把官方知识检索工具注册到 Agent。
 */
public class RagToolExtension implements ToolExtension {

    private final KnowledgeRetrievalTools tools;

    /**
     * 创建 RAG 工具扩展。
     *
     * @param knowledge  知识库
     * @param properties RAG 配置
     */
    public RagToolExtension(Knowledge knowledge, RagProperties properties) {
        this.tools = new KnowledgeRetrievalTools(knowledge, retrieveConfig(properties));
    }

    @Override
    public void register(Toolkit toolkit) {
        toolkit.registerTool(tools);
    }

    /** 构建检索配置：返回条数与最低相似度来自 RagProperties。 */
    static RetrieveConfig retrieveConfig(RagProperties properties) {
        return RetrieveConfig.builder()
                .limit(properties.getLimit())
                .scoreThreshold(properties.getScoreThreshold())
                .build();
    }

    /** 暴露内部工具对象，便于测试验证注册行为。 */
    KnowledgeRetrievalTools tools() {
        return tools;
    }
}
