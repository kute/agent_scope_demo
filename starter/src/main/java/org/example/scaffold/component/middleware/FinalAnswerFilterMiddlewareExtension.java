package org.example.scaffold.component.middleware;

import io.agentscope.core.middleware.FinalAnswerFilterMiddleware;
import io.agentscope.core.middleware.MiddlewareBase;
import org.example.scaffold.properties.MiddlewareProperties;
import org.example.scaffold.runtime.contract.MiddlewareExtension;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;

/**
 * 内置中间件扩展：按配置启用官方最终答案过滤。
 *
 * <p>开启后仅保留最后一轮 ReAct 推理的文本输出，工具调用轮次的旁白文本会被缓冲并抑制，
 * 适合希望聊天页只展示最终答复的场景；默认关闭以保持历史行为。
 */
@Component
public class FinalAnswerFilterMiddlewareExtension implements MiddlewareExtension, Ordered {

    private final MiddlewareProperties properties;
    private final MiddlewareBase middleware = new FinalAnswerFilterMiddleware();

    /**
     * 创建最终答案过滤扩展。
     *
     * @param properties 中间件配置
     */
    public FinalAnswerFilterMiddlewareExtension(MiddlewareProperties properties) {
        this.properties = properties;
    }

    @Override
    public int getOrder() {
        return 50;
    }

    @Override
    public MiddlewareBase middleware() {
        return properties.isFinalAnswerFilterEnabled() ? middleware : null;
    }
}
