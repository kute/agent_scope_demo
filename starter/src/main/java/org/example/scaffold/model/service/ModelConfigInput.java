package org.example.scaffold.model.service;

/**
 * 保存默认模型配置的入参（由管理端 / CLI 适配层构造后调用
 * {@link org.example.scaffold.model.service.ModelConfigService#saveConfig}）。
 *
 * <p>语义说明：
 * <ul>
 *   <li>{@code provider} / {@code modelName} 为空时表示继承 {@code demo.model.*}；</li>
 *   <li>{@code baseUrl} 为空时表示继承 {@code demo.model.base-url}；</li>
 *   <li>{@code apiKey} 非空时加密后写入数据库；为空时保留数据库已有密文；</li>
 *   <li>{@code clearApiKey=true} 时清除数据库密文，改为继承 {@code demo.model.api-key}；</li>
 *   <li>{@code stream} 为空时继承 {@code demo.model.stream}；</li>
 *   <li>{@code enabled} 为空时默认启用。</li>
 * </ul>
 */
public record ModelConfigInput(
        String provider,
        String modelName,
        String baseUrl,
        String apiKey,
        boolean clearApiKey,
        Boolean stream,
        Boolean enabled,
        String updatedBy) {

    @Override
    public String toString() {
        return "ModelConfigInput[provider="
                + provider
                + ", modelName="
                + modelName
                + ", baseUrl="
                + baseUrl
                + ", apiKey="
                + (apiKey == null || apiKey.isBlank() ? "" : "****")
                + ", clearApiKey="
                + clearApiKey
                + ", stream="
                + stream
                + ", enabled="
                + enabled
                + ", updatedBy="
                + updatedBy
                + "]";
    }
}
