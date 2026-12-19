package org.example.scaffold.controller.model.dto;

import java.util.Optional;
import org.example.scaffold.model.config.ModelConfig;

/**
 * 模型配置查询 / 更新接口的统一响应体。
 *
 * <p>只返回脱敏后的 API Key 摘要，不返回明文或密文；{@code active=false} 表示当前处于离线模式。
 */
public record ModelConfigResponse(
        boolean active,
        String source,
        String provider,
        String modelName,
        String baseUrl,
        boolean stream,
        String maskedApiKey) {

    /** 由当前生效配置构建响应；无生效配置时返回离线状态。 */
    public static ModelConfigResponse from(Optional<ModelConfig> config) {
        return config.map(ModelConfigResponse::from)
                .orElseGet(() -> new ModelConfigResponse(
                        false, "NONE", null, null, null, false, ""));
    }

    private static ModelConfigResponse from(ModelConfig config) {
        return new ModelConfigResponse(
                true,
                config.source().name(),
                config.provider(),
                config.modelName(),
                config.baseUrl(),
                config.stream(),
                config.maskedApiKey());
    }
}
