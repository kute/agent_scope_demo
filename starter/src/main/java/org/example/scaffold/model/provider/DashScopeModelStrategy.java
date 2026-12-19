package org.example.scaffold.model.provider;

import io.agentscope.core.model.Model;
import io.agentscope.extensions.model.dashscope.DashScopeChatModel;
import io.agentscope.extensions.model.dashscope.formatter.DashScopeChatFormatter;
import org.springframework.stereotype.Component;

/** 阿里云百炼模型客户端构建策略。 */
@Component
public class DashScopeModelStrategy implements ModelStrategy {

    /** 返回百炼提供方标识。 */
    @Override
    public String provider() {
        return "dashscope";
    }

    /** 创建百炼客户端；未指定 baseUrl 时使用 SDK 默认端点。 */
    @Override
    public Model create(String modelName, String baseUrl, boolean stream, String apiKey) {
        DashScopeChatModel.Builder builder = DashScopeChatModel.builder()
                .apiKey(apiKey)
                .modelName(modelName)
                .stream(stream)
                .formatter(new DashScopeChatFormatter());
        if (!baseUrl.isEmpty()) {
            builder.baseUrl(baseUrl);
        }
        return builder.build();
    }
}
