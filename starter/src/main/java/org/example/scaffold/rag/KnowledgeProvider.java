package org.example.scaffold.rag;

import io.agentscope.core.rag.Knowledge;
import org.example.scaffold.properties.RagProperties;

/**
 * RAG 知识库提供方 SPI：新增向量库/知识库后端时实现该接口并声明为 Spring Bean。
 */
public interface KnowledgeProvider {

    /**
     * 提供方名称，对应 {@code demo.agent.rag.provider}。
     *
     * @return 提供方名称
     */
    String name();

    /**
     * 根据配置构建知识库实例。
     *
     * @param properties RAG 配置
     * @return 知识库实例
     */
    Knowledge build(RagProperties properties);
}
