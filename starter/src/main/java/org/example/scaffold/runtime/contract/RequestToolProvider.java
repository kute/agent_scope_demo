package org.example.scaffold.runtime.contract;

import io.agentscope.core.tool.ToolRequestConfig;

/**
 * 请求级工具提供方 SPI：业务方实现并声明为 Spring Bean，即可按每次运行的命令动态追加
 * 只对本次请求生效的工具（通过 {@code RuntimeContext.setToolRequestConfig} 注入）。
 *
 * <p>多个提供方按 Spring 排序依次合并，后出现的同名工具覆盖先出现的定义。
 */
public interface RequestToolProvider {

    /**
     * 解析本次请求的工具配置。
     *
     * @param command 本次执行命令
     * @return 工具请求配置；无请求级工具时返回 {@link ToolRequestConfig#NONE}
     */
    ToolRequestConfig resolve(AgentCommand command);
}
