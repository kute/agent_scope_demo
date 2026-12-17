package org.example.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.zaxxer.hikari.HikariDataSource;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionMode;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.UserMessage;
import io.agentscope.core.state.AgentState;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.core.state.VersionedState;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.sql.DataSource;
import org.example.component.PermissionConfig;
import org.example.persistence.JdbcPermissionStateStore;
import org.example.persistence.PermissionAwareAgentStateStore;
import org.example.persistence.PermissionStateStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * Spring 装配测试：验证 {@code spring.datasource.*} 配置（SQLite）能正确装配
 * DataSource、AgentStateStore 与 PermissionStateStore，并自动创建数据库目录与数据表。
 */
class PersistenceConfigurationTest {

    @TempDir
    Path tempDir;

    @Test
    void sqliteDataSourceAndStoresShouldBeWiredBySpringConfiguration() {
        Path databaseFile = tempDir.resolve("nested").resolve("db").resolve("agentscope.db");
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class))
                .withUserConfiguration(PersistenceConfiguration.class)
                .withBean(PermissionContextState.class,
                        () -> PermissionConfig.create(PermissionMode.DEFAULT, tempDir))
                .withPropertyValues(
                        "spring.datasource.url=jdbc:sqlite:" + databaseFile.toAbsolutePath(),
                        "spring.datasource.driver-class-name=org.sqlite.JDBC")
                .run(context -> {
                    assertThat(context).hasNotFailed();

                    // SQLite：自动创建数据库文件所在目录，连接池固定单连接
                    assertThat(Files.isDirectory(databaseFile.getParent())).isTrue();
                    DataSource dataSource = context.getBean(DataSource.class);
                    assertThat(dataSource).isInstanceOf(HikariDataSource.class);
                    assertEquals(1, ((HikariDataSource) dataSource).getMaximumPoolSize());

                    // Bean 类型符合预期
                    AgentStateStore agentStateStore = context.getBean(AgentStateStore.class);
                    assertThat(agentStateStore).isInstanceOf(PermissionAwareAgentStateStore.class);
                    PermissionStateStore permissionStateStore =
                            context.getBean(PermissionStateStore.class);
                    assertThat(permissionStateStore).isInstanceOf(JdbcPermissionStateStore.class);

                    // 官方 JdbcAgentStateStore 与权限表均已建表
                    Set<String> tables = new HashSet<>();
                    try (Connection connection = dataSource.getConnection();
                            Statement statement = connection.createStatement();
                            ResultSet resultSet = statement.executeQuery(
                                    "SELECT name FROM sqlite_master WHERE type = 'table'")) {
                        while (resultSet.next()) {
                            tables.add(resultSet.getString(1));
                        }
                    }
                    assertThat(tables).contains(
                            "agentscope_sessions", JdbcPermissionStateStore.TABLE_NAME);

                    // 通过 Spring Bean 写入并读回，验证权限表写入路径（SQLite upsert）
                    PermissionContextState permission =
                            PermissionConfig.create(PermissionMode.EXPLORE, tempDir);
                    permissionStateStore.save("u1", "s1", permission);
                    assertEquals(PermissionMode.EXPLORE,
                            permissionStateStore.find("u1", "s1").orElseThrow().getMode());

                    // AgentState 保存与 CAS 版本递增
                    VersionedState<AgentState> fresh = agentStateStore.getVersioned(
                            "u1", "s2", "agent_state", AgentState.class);
                    assertEquals(PermissionMode.DEFAULT,
                            fresh.value().getPermissionContext().getMode());
                    AgentState state = fresh.value();
                    state.setSummary("spring-wired");
                    long version = agentStateStore.saveIfVersion(
                            "u1", "s2", "agent_state", state, fresh.version());
                    assertEquals(1L, version);
                    assertEquals("spring-wired", agentStateStore
                            .get("u1", "s2", "agent_state", AgentState.class)
                            .orElseThrow().getSummary());
                });
    }

    @Test
    void agentStatePropertiesShouldControlContextTrimmingThroughSpringChain() {
        Path databaseFile = tempDir.resolve("trimming.db");
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class))
                .withUserConfiguration(PersistenceConfiguration.class)
                .withBean(PermissionContextState.class,
                        () -> PermissionConfig.create(PermissionMode.DEFAULT, tempDir))
                .withPropertyValues(
                        "spring.datasource.url=jdbc:sqlite:" + databaseFile.toAbsolutePath(),
                        "spring.datasource.driver-class-name=org.sqlite.JDBC",
                        "demo.agent-state.context-keep-messages=2")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    AgentStateStore store = context.getBean(AgentStateStore.class);
                    AgentState state = AgentState.builder()
                            .userId("u1")
                            .sessionId("s1")
                            .context(List.of(
                                    new UserMessage("u1"),
                                    new UserMessage("u2"),
                                    new UserMessage("u3")))
                            .build();

                    store.save("u1", "s1", "agent_state", state);

                    AgentState loaded = store
                            .get("u1", "s1", "agent_state", AgentState.class)
                            .orElseThrow();
                    assertThat(loaded.getContext())
                            .extracting(msg -> ((TextBlock) msg.getContent().get(0)).getText())
                            .containsExactly("u2", "u3");
                });
    }
}
