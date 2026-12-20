package org.example.scaffold.runtime.contract;

import io.agentscope.core.middleware.MiddlewareBase;

/**
 * 中间件扩展契约：业务方实现该接口并声明为 Spring Bean，即可把 {@link MiddlewareBase} 挂载到 Agent。
 *
 * <p>多个实现按 Spring {@code @Order} / {@link org.springframework.core.Ordered} 排序后依次挂载；
 * 返回 {@code null} 表示本次不挂载，框架会跳过并记录 debug 日志。
 */
public interface MiddlewareExtension {

    /**
     * 返回需要挂载的中间件实例。
     *
     * @return 中间件；返回 {@code null} 表示跳过
     */
    MiddlewareBase middleware();
}
