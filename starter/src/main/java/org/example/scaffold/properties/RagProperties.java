package org.example.scaffold.properties;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.Data;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * RAG 知识库配置，绑定 {@code demo.agent.rag.*}。
 *
 * <p>支持 {@code simple}（本地向量库 + Embedding）与 {@code bailian}（阿里云百炼知识库）两种示例；
 * 检索可以以显式工具（{@code mode=tool}）或自动注入上下文（{@code mode=auto}）方式接入 Agent。
 * 所有凭据只从环境变量或本地忽略文件注入，不参与 toString。
 */
@Data
@Validated
@ConfigurationProperties(prefix = "demo.agent.rag")
public class RagProperties {

    /** 是否启用 RAG。 */
    private boolean enabled = false;

    /** 知识库实现：{@code simple} / {@code bailian}。 */
    @Pattern(regexp = "simple|bailian", message = "demo.agent.rag.provider 仅支持 simple / bailian")
    private String provider = "simple";

    /** 接入方式：{@code tool} 暴露检索工具；{@code auto} 每次调用前自动检索并注入临时上下文。 */
    @Pattern(regexp = "tool|auto", message = "demo.agent.rag.mode 仅支持 tool / auto")
    private String mode = "tool";

    /** 默认返回片段数。 */
    @Min(1)
    private int limit = 5;

    /** 最低相似度阈值（0~1）。 */
    @DecimalMin("0.0")
    @DecimalMax("1.0")
    private double scoreThreshold = 0.5;

    /** 本地 SimpleKnowledge 配置。 */
    private Simple simple = new Simple();

    /** 百炼知识库配置。 */
    private Bailian bailian = new Bailian();

    /** 是否在启动时从目录导入文档（仅 simple 示例支持）。 */
    private boolean ingestEnabled = false;

    /** 启动导入目录（相对路径按工作目录解析）。 */
    private String ingestDir = "";
    /** 文本切分块大小。 */
    @Min(50)
    private int chunkSize = 500;
    /** 文本切分重叠字符数。 */
    @Min(0)
    private int chunkOverlap = 50;
    /** 单个文档最大读取字节数。 */
    @Min(1024)
    private long maxIngestFileBytes = 2 * 1024 * 1024L;

    /** SimpleKnowledge 配置。 */
    @Data
    public static class Simple {

        /** Embedding 提供方：{@code dashscope} / {@code openai}。 */
        @Pattern(regexp = "dashscope|openai", message = "demo.agent.rag.simple.embedding-provider 仅支持 dashscope / openai")
        private String embeddingProvider = "dashscope";

        /** Embedding 模型名。 */
        @NotBlank
        private String embeddingModel = "text-embedding-v3";

        /** Embedding 维度。 */
        @Min(1)
        private int dimensions = 1024;

        /** Embedding API Key；敏感字段，不参与 toString。 */
        @ToString.Exclude
        private String apiKey = "";

        /** Embedding 自定义端点，可为空。 */
        private String baseUrl = "";
    }

    /** 百炼知识库配置。 */
    @Data
    public static class Bailian {

        /** 访问密钥 ID；敏感字段，不参与 toString。 */
        @ToString.Exclude
        private String accessKeyId = "";

        /** 访问密钥 Secret；敏感字段，不参与 toString。 */
        @ToString.Exclude
        private String accessKeySecret = "";

        /** 百炼业务空间 ID。 */
        private String workspaceId = "";

        /** 知识库索引 ID。 */
        private String indexId = "";

        /** 服务端点，可为空使用官方默认。 */
        private String endpoint = "";

        /** 向量检索 TopK。 */
        private Integer denseSimilarityTopK = 5;

        /** 稀疏检索 TopK。 */
        private Integer sparseSimilarityTopK = 5;

        /** 是否启用重排。 */
        private boolean enableReranking = false;

        /** 是否启用改写。 */
        private boolean enableRewrite = false;
    }
}
