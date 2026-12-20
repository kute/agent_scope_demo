package org.example.demo.extension;

import io.agentscope.core.middleware.MiddlewareBase;
import org.example.scaffold.component.middleware.StopOnAllDeniedMiddleware;
import org.example.scaffold.runtime.contract.MiddlewareExtension;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;

/**
 * 演示中间件扩展：注册“全部工具被拒绝即停止本轮”的中间件。
 */
@Component
public class DemoStopOnAllDeniedMiddlewareExtension
        implements MiddlewareExtension, Ordered {

    private final StopOnAllDeniedMiddleware stopOnAllDeniedMiddleware;

    public DemoStopOnAllDeniedMiddlewareExtension(StopOnAllDeniedMiddleware stopOnAllDeniedMiddleware) {
        this.stopOnAllDeniedMiddleware = stopOnAllDeniedMiddleware;
    }

    @Override
    public MiddlewareBase middleware() {
        return stopOnAllDeniedMiddleware;
    }

    @Override
    public int getOrder() {
        return 200;
    }
}
