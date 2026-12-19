package org.example.scaffold.model.config;

import java.util.Locale;

/**
 * 已解析生效的模型配置（运行期内存对象）。
 *
 * <p>字段含义：
 * <ul>
 *   <li>{@code provider}：模型提供方（{@code dashscope} / {@code openai}），已归一化为小写；</li>
 *   <li>{@code modelName}：模型名称；</li>
 *   <li>{@code baseUrl}：可选的自定义端点，已去除首尾空白；</li>
 *   <li>{@code apiKey}：明文 API Key，仅存在于内存用于构建客户端，日志与 {@link #toString()} 均脱敏；</li>
 *   <li>{@code stream}：是否启用流式输出；</li>
 *   <li>{@code source}：配置来源，便于日志与演示概览展示。</li>
 * </ul>
 */
public record ModelConfig(
        String provider,
        String modelName,
        String baseUrl,
        String apiKey,
        boolean stream,
        Source source) {

    /** 配置来源。 */
    public enum Source {
        /** 数据库 {@code agentscope_model_config} 中的启用配置（字段为空时继承 Spring 配置）。 */
        DATABASE,
        /** Spring 配置 {@code demo.model.*} 兜底配置。 */
        PROPERTIES
    }

    public ModelConfig {
        provider = provider == null ? "" : provider.trim().toLowerCase(Locale.ROOT);
        modelName = modelName == null ? "" : modelName.trim();
        baseUrl = baseUrl == null || baseUrl.isBlank() ? null : baseUrl.trim();
    }

    /** 是否已提供 API Key。 */
    public boolean hasApiKey() {
        return apiKey != null && !apiKey.isBlank();
    }

    /** 脱敏后的 API Key 摘要，仅用于展示或日志，不暴露明文。 */
    public String maskedApiKey() {
        if (apiKey == null || apiKey.isBlank()) {
            return "";
        }
        String trimmed = apiKey.trim();
        if (trimmed.length() <= 8) {
            return "****";
        }
        return trimmed.substring(0, 4) + "****" + trimmed.substring(trimmed.length() - 4);
    }

    @Override
    public String toString() {
        return "ModelConfig[provider="
                + provider
                + ", modelName="
                + modelName
                + ", baseUrl="
                + baseUrl
                + ", stream="
                + stream
                + ", source="
                + source
                + ", apiKey="
                + maskedApiKey()
                + "]";
    }
}
