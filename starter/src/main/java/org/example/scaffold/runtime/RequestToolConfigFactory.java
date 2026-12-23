package org.example.scaffold.runtime;

import io.agentscope.core.tool.SchemaOnlyTool;
import io.agentscope.core.tool.ToolMergeMode;
import io.agentscope.core.tool.ToolRequestConfig;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.example.scaffold.runtime.contract.AgentCommand;
import org.example.scaffold.runtime.contract.AgentRequestTool;
import org.example.scaffold.runtime.contract.RequestToolProvider;

/**
 * 请求级工具配置组装工具：合并请求携带的工具定义与 {@link RequestToolProvider} 的输出。
 */
public final class RequestToolConfigFactory {

    private RequestToolConfigFactory() {
    }

    /**
     * 组装本次请求的工具配置。
     *
     * @param command   执行命令
     * @param providers 提供方列表，可为空
     * @return 工具请求配置；无任何请求级工具时返回 {@link ToolRequestConfig#NONE}
     */
    public static ToolRequestConfig resolve(AgentCommand command, List<RequestToolProvider> providers) {
        Map<String, SchemaOnlyTool> tools = new LinkedHashMap<>();
        tools.putAll(fromCommand(command).externalTools());
        if (providers != null) {
            for (RequestToolProvider provider : providers) {
                if (provider == null) {
                    continue;
                }
                ToolRequestConfig config = provider.resolve(command);
                if (config != null && config.externalTools() != null) {
                    tools.putAll(config.externalTools());
                }
            }
        }
        if (tools.isEmpty()) {
            return ToolRequestConfig.NONE;
        }
        return new ToolRequestConfig(Map.copyOf(tools), ToolMergeMode.MERGE_EXTERNAL_PRIORITY);
    }

    /** 把命令中携带的请求级工具定义转换为官方配置。 */
    public static ToolRequestConfig fromCommand(AgentCommand command) {
        List<AgentRequestTool> requestTools = command == null ? null : command.requestTools();
        if (requestTools == null || requestTools.isEmpty()) {
            return ToolRequestConfig.NONE;
        }
        Map<String, SchemaOnlyTool> tools = new LinkedHashMap<>();
        for (AgentRequestTool tool : requestTools) {
            tools.put(tool.name(), new SchemaOnlyTool(
                    tool.name(), tool.description(), tool.parameters()));
        }
        return new ToolRequestConfig(Map.copyOf(tools), ToolMergeMode.MERGE_EXTERNAL_PRIORITY);
    }
}
