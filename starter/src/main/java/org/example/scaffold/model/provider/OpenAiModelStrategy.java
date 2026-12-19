package org.example.scaffold.model.provider;

import io.agentscope.core.model.Model;
import io.agentscope.extensions.model.openai.OpenAIChatModel;
import io.agentscope.extensions.model.openai.formatter.OpenAIChatFormatter;
import org.springframework.stereotype.Component;

/** OpenAI 及 OpenAI 兼容端点的模型客户端构建策略。 */
@Component
public class OpenAiModelStrategy implements ModelStrategy {

    /** 返回 OpenAI 提供方标识。 */
    @Override
    public String provider() {
        return "openai";
    }

    /** OpenAI 兼容客户端必须显式指定服务端点。 */
    @Override
    public void validate(String baseUrl) {
        if (baseUrl.isEmpty()) {
            throw new IllegalArgumentException(
                    "provider=openai 时必须配置 base-url（例如 https://api.openai.com/v1）");
        }
    }

    /** 创建 OpenAI 兼容客户端。 */
    @Override
    public Model create(String modelName, String baseUrl, boolean stream, String apiKey) {
        return OpenAIChatModel.builder()
                .apiKey(apiKey)
                .baseUrl(baseUrl)
                .modelName(modelName)
                .stream(stream)
                .formatter(new OpenAIChatFormatter())
                .build();
    }
}
