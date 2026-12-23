package org.example.scaffold.runtime;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.agentscope.core.model.Model;
import io.agentscope.core.state.InMemoryAgentStateStore;
import io.agentscope.harness.agent.HarnessAgent;
import java.nio.file.Path;
import java.util.List;
import org.example.scaffold.component.compaction.CompactionConfiguration;
import org.example.scaffold.component.tools.ExternalExecutionTool;
import org.example.scaffold.properties.AgentProperties;
import org.example.scaffold.properties.CompactionProperties;
import org.example.scaffold.properties.ToolGroupProperties;
import org.example.scaffold.runtime.contract.AgentCommand;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;

/** 工具组装配测试：工具组创建、工具归属与 meta 工具启用。 */
class AgentFactoryToolGroupTest {

    @TempDir
    Path tempDir;

    @SuppressWarnings("unchecked")
    @Test
    void shouldCreateConfiguredToolGroup() {
        AgentProperties properties = new AgentProperties();
        properties.setWorkspace(tempDir.resolve("workspace"));
        properties.setCompactionEnabled(false);
        properties.setMemoryEnabled(false);
        properties.setSkillsEnabled(false);
        properties.setPlanModeEnabled(false);
        properties.setSubagentsEnabled(false);
        Model model = mock(Model.class);
        when(model.getModelName()).thenReturn("mock-model");
        ObjectProvider<org.example.scaffold.workspace.WorkspaceInitializer> provider =
                mock(ObjectProvider.class);
        AgentFactory factory = new AgentFactory(
                properties,
                new CompactionConfiguration(new CompactionProperties()),
                model,
                new InMemoryAgentStateStore(),
                provider,
                List.of(toolkit -> toolkit.registerTool(new ExternalExecutionTool())),
                List.of(),
                List.of());
        ToolGroupProperties groups = new ToolGroupProperties();
        ToolGroupProperties.Group group = new ToolGroupProperties.Group();
        group.setName("external");
        group.setDescription("外部工具组");
        group.setActive(true);
        group.setTools(List.of("external_sync"));
        groups.setGroups(List.of(group));
        factory.setToolGroupProperties(groups);

        HarnessAgent agent = factory.create(new AgentCommand("run-1", "s-1", "u-1", "hi", null));
        try {
            assertNotNull(agent.getToolkit().getToolGroup("external"));
            assertTrue(agent.getToolkit().getToolGroup("external").containsTool("external_sync"));
            assertTrue(agent.getToolkit().getToolNames().contains("reset_equipped_tools"));
        } finally {
            agent.close();
        }
    }
}
