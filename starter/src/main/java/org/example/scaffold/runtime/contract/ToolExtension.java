package org.example.scaffold.runtime.contract;

import io.agentscope.core.tool.Toolkit;

/**
 * 工具扩展契约：业务方实现该接口并声明为 Spring Bean，即可把自定义工具注册进每次新建的 {@link Toolkit}。
 *
 * <p>约定：
 * <ul>
 *   <li>实现类只负责“注册”，不负责创建 {@link Toolkit}；</li>
 *   <li>同一个实现可能在每次创建 Agent 时被调用，必须保持无状态或线程安全；</li>
 *   <li>工具对象本身可以复用，但不要在 {@code register} 中做耗时初始化。</li>
 * </ul>
 */
public interface ToolExtension {

    /**
     * 把自定义工具注册到指定 Toolkit。
     *
     * @param toolkit 本次 Agent 实例独占的工具集
     */
    void register(Toolkit toolkit);
}
