package org.example.demo.extension;

import io.agentscope.core.tool.Toolkit;
import org.example.scaffold.component.tools.DeleteNoteTool;
import org.example.scaffold.component.tools.WorkspaceTools;
import org.example.scaffold.runtime.contract.ToolExtension;
import org.springframework.stereotype.Component;

/**
 * 演示工具扩展：把示例工作区工具注册进每次新建的 Toolkit。
 *
 * <p>业务方新增工具时，参照本类实现 {@link ToolExtension} 并声明为 Bean 即可。
 */
@Component
public class DemoToolExtension implements ToolExtension {

    private final WorkspaceTools workspaceTools;
    private final DeleteNoteTool deleteNoteTool;

    public DemoToolExtension(WorkspaceTools workspaceTools, DeleteNoteTool deleteNoteTool) {
        this.workspaceTools = workspaceTools;
        this.deleteNoteTool = deleteNoteTool;
    }

    @Override
    public void register(Toolkit toolkit) {
        toolkit.registerTool(workspaceTools);
        toolkit.registerTool(deleteNoteTool);
    }
}
