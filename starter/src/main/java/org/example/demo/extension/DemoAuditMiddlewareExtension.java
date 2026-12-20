package org.example.demo.extension;

import io.agentscope.core.middleware.MiddlewareBase;
import org.example.scaffold.component.middleware.AuditLogMiddleware;
import org.example.scaffold.runtime.contract.MiddlewareExtension;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;

/**
 * 演示中间件扩展：注册审计日志中间件（最高优先级，包裹其余中间件）。
 */
@Component
public class DemoAuditMiddlewareExtension implements MiddlewareExtension, Ordered {

    private final AuditLogMiddleware auditLogMiddleware;

    public DemoAuditMiddlewareExtension(AuditLogMiddleware auditLogMiddleware) {
        this.auditLogMiddleware = auditLogMiddleware;
    }

    @Override
    public MiddlewareBase middleware() {
        return auditLogMiddleware;
    }

    @Override
    public int getOrder() {
        return 100;
    }
}
