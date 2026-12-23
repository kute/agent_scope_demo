package org.example.scaffold.properties;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 内置中间件开关配置，绑定 {@code demo.agent.middleware.*}。
 *
 * <p>用于开启 SDK 自带中间件的可选增强能力，默认保持与历史行为一致。
 */
@Data
@ConfigurationProperties(prefix = "demo.agent.middleware")
public class MiddlewareProperties {

    /** 是否启用最终答案过滤：仅向前端输出最后一轮推理文本，抑制工具调用轮次的旁白。 */
    private boolean finalAnswerFilterEnabled = false;
}
