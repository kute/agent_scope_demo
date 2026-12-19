package org.example.scaffold.properties;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 模型兜底配置，绑定 {@code application.yml} 中的 {@code demo.model.*}。
 *
 * <p>独立的 Spring Properties Bean：API Key、模型名、端点、是否流式等由 Spring 外部化配置管理，
 * 支持以下任意来源（优先级从高到低）：
 * <ul>
 *   <li>命令行参数：{@code --demo.model.api-key=sk-xxx}；</li>
 *   <li>环境变量（宽松绑定）：{@code DEMO_MODEL_API_KEY=sk-xxx}；</li>
 *   <li>{@code application-local.yml} 中的 {@code demo.model.api-key}（本地敏感配置，不入库）；</li>
 *   <li>其他 Spring PropertySource（配置中心、测试属性等）。</li>
 * </ul>
 *
 * <p>运行时由 {@code ModelConfigService} 与数据库 {@code agentscope_model_config} 合并：
 * 数据库存在启用配置时优先使用数据库（空字段继承本配置），否则整体回退到本配置。
 * 合并后仍无可用 API Key 时应用仍可启动，Runner 打印离线组件说明。
 */
@Data
@Validated
@ConfigurationProperties(prefix = "demo.model")
public class ModelProperties {

    /** 模型提供方：当前示例支持 {@code dashscope}（阿里云百炼）与 {@code openai}（OpenAI 及兼容接口）。 */
    @NotBlank
    private String provider = "dashscope";

    /** API Key；数据库与本配置均无 Key 时进入离线说明模式。 */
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

}
