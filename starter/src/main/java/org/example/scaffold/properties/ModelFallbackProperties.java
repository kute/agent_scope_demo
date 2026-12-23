package org.example.scaffold.properties;

import jakarta.validation.constraints.Min;
import lombok.Data;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 模型回退配置，绑定 {@code demo.model.fallback.*}。
 *
 * <p>主模型仍由数据库 {@code agentscope_model_config} 与 {@code demo.model.*} 决定；
 * 本配置提供可选的备用模型，主模型连续失败达到 {@code maxRetries} 后由 SDK 切换到备用模型。
 * 备用模型 API Key 只从环境变量或本地忽略文件注入，日志与 toString 均脱敏。
 */
@Data
@Validated
@ConfigurationProperties(prefix = "demo.model.fallback")
public class ModelFallbackProperties {

    /** 是否启用模型回退。 */
    private boolean enabled = false;

    /** 备用模型提供方，与 {@code ModelStrategy#provider()} 对齐。 */
    private String provider = "";

    /** 备用模型名称。 */
    private String modelName = "";

    /** 备用模型自定义端点，可为空。 */
    private String baseUrl = "";

    /** 备用模型 API Key；敏感字段，不参与 toString。 */
    @ToString.Exclude
    private String apiKey = "";

    /** 备用模型是否流式输出。 */
    private boolean stream = true;

    /** 主模型连续失败多少次后切换到备用模型。 */
    @Min(1)
    private int maxRetries = 2;

    /** 是否已配置备用模型。 */
    public boolean isConfigured() {
        return enabled && provider != null && !provider.isBlank()
                && modelName != null && !modelName.isBlank();
    }

    /** 是否已配置 API Key。 */
    public boolean hasApiKey() {
        return apiKey != null && !apiKey.isBlank();
    }
}
