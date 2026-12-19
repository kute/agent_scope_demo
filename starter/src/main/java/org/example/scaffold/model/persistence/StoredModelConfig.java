package org.example.scaffold.model.persistence;

/**
 * 数据库模型配置行（单条默认配置，主键固定为 {@code 1}）。
 *
 * <p>字段为空表示继承 Spring {@code demo.model.*} 配置：
 * <ul>
 *   <li>{@code provider} / {@code modelName} 为空串时继承兜底配置；</li>
 *   <li>{@code baseUrl} 为 {@code null} 时继承兜底配置；</li>
 *   <li>{@code apiKeyEncrypted} 为 {@code null} 时继承兜底配置中的 API Key；</li>
 *   <li>{@code stream} 为 {@code null} 时继承兜底配置。</li>
 * </ul>
 *
 * <p>{@code apiKeyEncrypted} 必须为 {@code ENC1:} 前缀的 AES-GCM 密文，数据库不保存明文。
 */
public record StoredModelConfig(
        String provider,
        String modelName,
        String baseUrl,
        String apiKeyEncrypted,
        Boolean stream,
        boolean enabled,
        long updatedAt,
        String updatedBy) {

    public StoredModelConfig {
        provider = provider == null ? "" : provider.trim();
        modelName = modelName == null ? "" : modelName.trim();
        baseUrl = baseUrl == null || baseUrl.isBlank() ? null : baseUrl.trim();
        apiKeyEncrypted = apiKeyEncrypted == null || apiKeyEncrypted.isBlank()
                ? null
                : apiKeyEncrypted.trim();
        updatedBy = updatedBy == null || updatedBy.isBlank() ? null : updatedBy.trim();
    }

    @Override
    public String toString() {
        return "StoredModelConfig[provider="
                + provider
                + ", modelName="
                + modelName
                + ", baseUrl="
                + baseUrl
                + ", apiKeyEncrypted="
                + (apiKeyEncrypted == null ? "" : "****")
                + ", stream="
                + stream
                + ", enabled="
                + enabled
                + ", updatedAt="
                + updatedAt
                + ", updatedBy="
                + updatedBy
                + "]";
    }
}
