package org.example.config;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 模型配置，绑定 {@code application.yml} 中的 {@code demo.model.*}。
 *
 * <p>独立的 Spring Properties Bean：API Key、模型名、端点、是否流式等全部由 Spring 外部化配置管理，
 * 支持以下任意来源（优先级从高到低）：
 * <ul>
 *   <li>命令行参数：{@code --demo.model.api-key=sk-xxx}；</li>
 *   <li>环境变量（宽松绑定）：{@code DEMO_MODEL_API_KEY=sk-xxx}；</li>
 *   <li>{@code application-local.yml} 中的 {@code demo.model.api-key}（本地敏感配置，不入库）；</li>
 *   <li>其他 Spring PropertySource（配置中心、测试属性等）。</li>
 * </ul>
 *
 * <p>API Key 留空时应用仍可启动：{@code agentModel} 与 {@code harnessAgent} Bean
 * 通过条件装配跳过，由 Runner 打印离线组件说明。
 */
@Validated
@ConfigurationProperties(prefix = "demo.model")
public class ModelProperties {

    /** 模型提供方：当前示例支持 {@code dashscope}（阿里云百炼）与 {@code openai}（OpenAI 及兼容接口）。 */
    @NotBlank
    private String provider = "dashscope";

    /** API Key；为空时进入离线说明模式。 */
    private String apiKey = "";

    /** 模型名称。 */
    @NotBlank
    private String modelName = "qwen-plus";

    /** 可选的自定义端点（兼容网关或代理）。 */
    private String baseUrl = "";

    /** 是否启用流式输出（配合 streamEvents 实时展示增量事件）。 */
    private boolean stream = true;

    /** 是否已配置 API Key。 */
    public boolean hasApiKey() {
        return apiKey != null && !apiKey.isBlank();
    }

    public String getProvider() {
        return provider;
    }

    public void setProvider(String provider) {
        this.provider = provider;
    }

    public String getApiKey() {
        return apiKey;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey;
    }

    public String getModelName() {
        return modelName;
    }

    public void setModelName(String modelName) {
        this.modelName = modelName;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public boolean isStream() {
        return stream;
    }

    public void setStream(boolean stream) {
        this.stream = stream;
    }
}
