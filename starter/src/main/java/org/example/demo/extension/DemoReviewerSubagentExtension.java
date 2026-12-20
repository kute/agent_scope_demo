package org.example.demo.extension;

import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.subagent.SubagentDeclaration;
import io.agentscope.harness.agent.subagent.WorkspaceMode;
import java.util.List;
import org.example.scaffold.properties.AgentProperties;
import org.example.scaffold.runtime.contract.AgentBuilderExtension;
import org.springframework.stereotype.Component;

/**
 * 演示 Builder 扩展：注册只读审阅子 Agent（reviewer）。
 *
 * <p>受 {@code demo.agent.subagents-enabled} 控制；关闭时不追加声明，由 {@code AgentFactory}
 * 在基线中调用 {@code disableSubagents()}。
 */
@Component
public class DemoReviewerSubagentExtension implements AgentBuilderExtension {

    private final AgentProperties properties;

    public DemoReviewerSubagentExtension(AgentProperties properties) {
        this.properties = properties;
    }

    @Override
    public void extend(HarnessAgent.Builder builder) {
        if (!properties.isSubagentsEnabled()) {
            return;
        }
        builder.subagent(SubagentDeclaration.builder()
                .name("reviewer")
                .description("文档与代码审阅子 Agent：对指定文件或内容做独立审阅，输出问题清单与改进建议。")
                .inlineAgentsBody("""
                        你是一个审阅子 Agent。
                        1. 使用 read_file / grep_files / list_files 收集必要上下文；
                        2. 从正确性、可读性、风险三个维度列出问题，指明文件与原因；
                        3. 最后给出整体评价（1-5 分）和不超过 3 条优先改进建议。
                        不要修改任何文件，信息不足时如实说明。
                        """)
                .workspaceMode(WorkspaceMode.SHARED)
                .steps(6)
                .persistSession(true)
                .tools(List.of("read_file", "grep_files", "list_files"))
                .build());
    }
}
