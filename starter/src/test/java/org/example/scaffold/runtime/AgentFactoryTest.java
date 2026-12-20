package org.example.scaffold.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.agentscope.core.model.Model;
import io.agentscope.core.state.InMemoryAgentStateStore;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.harness.agent.HarnessAgent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.example.scaffold.component.compaction.CompactionConfiguration;
import org.example.scaffold.component.middleware.AuditLogMiddleware;
import org.example.scaffold.component.tools.WorkspaceTools;
import org.example.scaffold.properties.AgentProperties;
import org.example.scaffold.properties.CompactionProperties;
import org.example.scaffold.runtime.contract.AgentBuilderExtension;
import org.example.scaffold.runtime.contract.AgentCommand;
import org.example.scaffold.runtime.contract.MiddlewareExtension;
import org.example.scaffold.runtime.contract.ToolExtension;
import org.example.scaffold.workspace.WorkspaceInitializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;

/**
 * AgentFactory 装配测试：验证 Extension 按序生效、每次创建独立实例、工作区只初始化一次。
 */
class AgentFactoryTest {

    @TempDir
    Path tempDir;

    @SuppressWarnings("unchecked")
    @Test
    void shouldCreateIndependentAgentsAndApplyExtensions() throws Exception {
        AgentProperties properties = new AgentProperties();
        properties.setWorkspace(tempDir.resolve("workspace"));
        // 测试聚焦 Extension 机制，关闭依赖外部资源的能力。
        properties.setCompactionEnabled(false);
        properties.setMemoryEnabled(false);
        properties.setSkillsEnabled(false);
        properties.setPlanModeEnabled(false);
        properties.setSubagentsEnabled(false);
        properties.setName("factory-test-agent");
        properties.setAgentId("factory-test-agent-id");
        properties.setMaxIters(7);

        Model model = mock(Model.class);
        when(model.getModelName()).thenReturn("mock-model");

        AtomicInteger initCount = new AtomicInteger();
        WorkspaceInitializer initializer = workspace -> {
            initCount.incrementAndGet();
            Files.createDirectories(workspace);
            Files.writeString(workspace.resolve("AGENTS.md"), "# test");
        };
        ObjectProvider<WorkspaceInitializer> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(initializer);

        AtomicInteger toolCalls = new AtomicInteger();
        ToolExtension toolExtension = toolkit -> {
            toolCalls.incrementAndGet();
            toolkit.registerTool(new WorkspaceTools(tempDir.resolve("notes")));
        };
        AtomicInteger middlewareCalls = new AtomicInteger();
        MiddlewareExtension middlewareExtension = () -> {
            middlewareCalls.incrementAndGet();
            return new AuditLogMiddleware();
        };
        AtomicInteger builderCalls = new AtomicInteger();
        AgentBuilderExtension builderExtension = builder -> {
            builderCalls.incrementAndGet();
            builder.description("由 Extension 设置");
        };

        AgentFactory factory = new AgentFactory(
                properties,
                new CompactionConfiguration(new CompactionProperties()),
                model,
                new InMemoryAgentStateStore(),
                provider,
                List.of(toolExtension),
                List.of(middlewareExtension),
                List.of(builderExtension));

        AgentCommand command = new AgentCommand("run-1", "s-1", "u-1", "你好", "trace-1");
        HarnessAgent first = factory.create(command);
        HarnessAgent second = factory.create(command);
        try {
            assertNotSame(first, second);
            assertEquals("factory-test-agent", first.getName());
            // HarnessAgent.getAgentId() 由 SDK 内部的 ReActAgent 生成，Builder.agentId 仅作为配置透传，不断言具体值。
            assertEquals(7, first.getMaxIters());
            assertEquals("由 Extension 设置", first.getDescription());
            Toolkit toolkit = first.getToolkit();
            assertTrue(toolkit != null);

            assertEquals(1, initCount.get(), "工作区初始化应只执行一次");
            assertTrue(Files.exists(properties.getWorkspace().resolve("AGENTS.md")));
            assertEquals(2, toolCalls.get(), "每次创建都应调用工具 Extension");
            assertEquals(2, middlewareCalls.get(), "每次创建都应调用中间件 Extension");
            assertEquals(2, builderCalls.get(), "每次创建都应调用 Builder Extension");
        } finally {
            first.close();
            second.close();
        }
    }
}
