package org.example.scaffold.component.tools;

import io.agentscope.core.tool.Toolkit;
import org.example.scaffold.runtime.contract.ToolExtension;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 外部执行示例工具扩展：仅在 {@code demo.agent.external-tools.enabled=true} 时注册。
 */
@Component
@ConditionalOnProperty(prefix = "demo.agent.external-tools", name = "enabled", havingValue = "true")
public class ExternalExecutionToolExtension implements ToolExtension {

    private final ExternalExecutionTool tool = new ExternalExecutionTool();

    @Override
    public void register(Toolkit toolkit) {
        toolkit.registerTool(tool);
    }
}
