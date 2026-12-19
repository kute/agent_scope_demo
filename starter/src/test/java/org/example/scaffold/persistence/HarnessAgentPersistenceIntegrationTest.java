package org.example.scaffold.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.agentscope.core.model.Model;
import io.agentscope.core.permission.PermissionMode;
import io.agentscope.core.state.AgentState;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.extensions.jdbc.dialect.AbstractJdbcDialect;
import io.agentscope.extensions.jdbc.state.JdbcAgentStateStore;
import io.agentscope.harness.agent.HarnessAgent;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.sqlite.SQLiteDataSource;

/**
 * 端到端持久化测试：通过真实的 {@link HarnessAgent} 修改权限模式与 AgentState，
 * 再新建一套数据库连接 / Store / Agent（模拟应用重启），验证数据从 SQLite 恢复。
 */
class HarnessAgentPersistenceIntegrationTest {

    @TempDir
    Path tempDir;

    private SQLiteDataSource dataSource() {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + tempDir.resolve("agent-harness.db").toAbsolutePath());
        SqlScriptRunner.execute(dataSource, "db/schema-sqlite.sql");
        return dataSource;
    }

    private PermissionAwareAgentStateStore store(SQLiteDataSource dataSource) {
        AbstractJdbcDialect dialect = AbstractJdbcDialect.from(dataSource)
                .autoCreateTable(false)
                .build();
        return new PermissionAwareAgentStateStore(
                new JdbcAgentStateStore(dataSource, dialect, false),
                new JdbcPermissionStateStore(dataSource),
                TestPermissionPolicy.create(PermissionMode.DEFAULT, tempDir));
    }

    private HarnessAgent agent(AgentStateStore store) {
        Model model = mock(Model.class);
        when(model.getModelName()).thenReturn("mock-model");
        return HarnessAgent.builder()
                .name("persistence-test-agent")
                .agentId("persistence-test-agent")
                .description("持久化端到端测试")
                .sysPrompt("你是持久化测试 Agent。")
                .model(model)
                .stateStore(store)
                .workspace(tempDir.resolve("workspace"))
                .build();
    }

    @Test
    void permissionModeAndAgentStateShouldSurviveAgentRestart() {
        SQLiteDataSource firstDataSource = dataSource();
        PermissionAwareAgentStateStore firstStore = store(firstDataSource);
        HarnessAgent firstAgent = agent(firstStore);
        try {
            // 新会话默认权限来自默认模板
            assertEquals(PermissionMode.DEFAULT,
                    firstAgent.getPermissionMode("u1", "s1"));

            // 运行期切换权限模式，期望自动落库
            firstAgent.setPermissionMode("u1", "s1", PermissionMode.BYPASS);
            assertEquals(PermissionMode.BYPASS,
                    firstAgent.getPermissionMode("u1", "s1"));

            // 修改 AgentState 字段并保存，期望随 agent_state 一并落库
            AgentState state = firstAgent.getDelegate().getAgentState("u1", "s1");
            state.setSummary("持久化摘要");
            firstAgent.getDelegate().saveAgentState("u1", "s1");
        } finally {
            firstAgent.close();
        }

        // 模拟应用重启：新的 DataSource / Store / Agent 实例
        SQLiteDataSource restartedDataSource = dataSource();
        PermissionAwareAgentStateStore restartedStore = store(restartedDataSource);
        HarnessAgent restartedAgent = agent(restartedStore);
        try {
            assertEquals(PermissionMode.BYPASS,
                    restartedAgent.getPermissionMode("u1", "s1"));
            AgentState reloaded =
                    restartedAgent.getDelegate().getAgentState("u1", "s1");
            assertNotNull(reloaded);
            assertEquals("持久化摘要", reloaded.getSummary());

            // 新会话仍使用默认权限，不受旧会话影响
            assertEquals(PermissionMode.DEFAULT,
                    restartedAgent.getPermissionMode("u1", "s2"));
        } finally {
            restartedAgent.close();
        }
    }
}
