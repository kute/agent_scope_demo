package org.example.scaffold.runtime.contract;

import io.agentscope.harness.agent.HarnessAgent;

/**
 * Builder 扩展契约：业务方实现该接口并声明为 Spring Bean，即可在框架基线之外追加
 * {@link HarnessAgent.Builder} 配置（例如子 Agent、额外 Harness 能力）。
 *
 * <p>框架会先应用默认基线（模型、状态存储、工作区、压缩、记忆、文件系统等），
 * 再按 {@code @Order} 顺序调用各 Extension。Extension 不应覆盖模型与状态存储等基础设施配置。
 */
public interface AgentBuilderExtension {

    /**
     * 向 Builder 追加配置。
     *
     * @param builder 已完成基础设施基线配置的 Builder
     */
    void extend(HarnessAgent.Builder builder);
}
