package org.example.scaffold.rag;

import io.agentscope.core.rag.Knowledge;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.properties.RagProperties;
import org.example.scaffold.runtime.contract.MiddlewareExtension;
import org.example.scaffold.runtime.contract.ToolExtension;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * RAG 装配：按配置选择知识库提供方，并以工具（tool）或自动检索中间件（auto）方式接入 Agent。
 */
@Configuration
@Slf4j
public class RagConfiguration {

    /**
     * 创建知识库：按 {@code demo.agent.rag.provider} 选择对应 SPI 实现。
     *
     * @param providers  所有知识库提供方
     * @param properties RAG 配置
     * @return 知识库
     */
    @Bean
    @ConditionalOnProperty(prefix = "demo.agent.rag", name = "enabled", havingValue = "true")
    public Knowledge ragKnowledge(List<KnowledgeProvider> providers, RagProperties properties) {
        String target = properties.getProvider() == null
                ? "simple"
                : properties.getProvider().trim().toLowerCase(java.util.Locale.ROOT);
        KnowledgeProvider provider = providers.stream()
                .filter(p -> p.name().equalsIgnoreCase(target))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(
                        "未找到 demo.agent.rag.provider=" + target + " 对应的实现"));
        log.info("[rag] 启用知识库：provider={}，mode={}，limit={}，scoreThreshold={}",
                target, properties.getMode(), properties.getLimit(), properties.getScoreThreshold());
        return provider.build(properties);
    }

    /**
     * 工具模式：注册官方知识检索工具。
     *
     * @param knowledge  知识库
     * @param properties RAG 配置
     * @return 工具扩展
     */
    @Bean
    @ConditionalOnExpression(
            "'${demo.agent.rag.enabled:false}' == 'true'"
                    + " and '${demo.agent.rag.mode:tool}' == 'tool'")
    public ToolExtension ragToolExtension(Knowledge knowledge, RagProperties properties) {
        return new RagToolExtension(knowledge, properties);
    }

    /**
     * 自动检索模式：每次调用前自动检索并注入临时上下文。
     *
     * @param knowledge  知识库
     * @param properties RAG 配置
     * @return 中间件扩展
     */
    @Bean
    @ConditionalOnExpression(
            "'${demo.agent.rag.enabled:false}' == 'true'"
                    + " and '${demo.agent.rag.mode:tool}' == 'auto'")
    public MiddlewareExtension ragAutoRetrieveMiddleware(
            Knowledge knowledge, RagProperties properties) {
        RagAutoRetrieveMiddleware middleware = new RagAutoRetrieveMiddleware(knowledge, properties);
        return () -> middleware;
    }

    /**
     * 启动导入器：仅在开启 ingest-enabled 时运行。
     *
     * @param knowledge  知识库
     * @param properties RAG 配置
     * @return 启动导入器
     */
    @Bean
    @ConditionalOnExpression(
            "'${demo.agent.rag.enabled:false}' == 'true'"
                    + " and '${demo.agent.rag.ingest-enabled:false}' == 'true'")
    public RagIngestRunner ragIngestRunner(Knowledge knowledge, RagProperties properties) {
        return new RagIngestRunner(knowledge, properties);
    }
}
