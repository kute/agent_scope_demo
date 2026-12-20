package org.example.scaffold.persistence;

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

import org.example.scaffold.common.crypto.SensitiveTextCipher;
import org.example.scaffold.persistence.config.PersistenceConfiguration;
import org.example.scaffold.persistence.message.ConversationMessageStore;
import org.example.scaffold.persistence.run.AgentRunStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.sqlite.SQLiteDataSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * Spring 装配测试：验证 {@code spring.datasource.*} 配置（SQLite）能正确装配
 * DataSource、AgentStateStore 与 PermissionStateStore；建表脚本由部署方执行，应用只校验表是否存在。
 */
class PersistenceConfigurationTest {

    private static final String PASSWORD = "unit-test-master-password-123";
    private static final String SALT = "0123456789abcdef0123456789abcdef";

    @TempDir
    Path tempDir;

    private static SensitiveTextCipher cipher() {
        return new SensitiveTextCipher(PASSWORD, SALT);
    }

    /** 模拟部署方初始化：执行 db/schema-sqlite.sql（应用本身不建表）。 */
    private void initSchema(Path databaseFile) throws Exception {
        Files.createDirectories(databaseFile.toAbsolutePath().getParent());
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + databaseFile.toAbsolutePath());
        SqlScriptRunner.execute(dataSource, "db/schema-sqlite.sql");
    }

    @Test
    void sqliteDataSourceAndStoresShouldBeWiredBySpringConfiguration() throws Exception {
        Path databaseFile = tempDir.resolve("nested").resolve("db").resolve("agentscope.db");
        initSchema(databaseFile);
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class))
                .withUserConfiguration(PersistenceConfiguration.class)
                .withBean(PermissionContextState.class,
                        () -> TestPermissionPolicy.create(PermissionMode.DEFAULT, tempDir))
                .withBean(SensitiveTextCipher.class, PersistenceConfigurationTest::cipher)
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
                    assertThat(context.getBean(AgentRunStore.class)).isNotNull();
                    assertThat(context.getBean(ConversationMessageStore.class)).isNotNull();

                    // 初始化脚本创建的状态表与权限表均已存在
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
                            "agentscope_sessions",
                            PermissionSql.TABLE_NAME,
                            "agent_run",
                            "conversation_message");

                    // 通过 Spring Bean 写入并读回，验证权限表写入路径（先 UPDATE 未命中再 INSERT）
                    PermissionContextState permission =
                            TestPermissionPolicy.create(PermissionMode.EXPLORE, tempDir);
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
    void agentStatePropertiesShouldControlContextTrimmingThroughSpringChain() throws Exception {
        Path databaseFile = tempDir.resolve("trimming.db");
        initSchema(databaseFile);
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class))
                .withUserConfiguration(PersistenceConfiguration.class)
                .withBean(PermissionContextState.class,
                        () -> TestPermissionPolicy.create(PermissionMode.DEFAULT, tempDir))
                .withBean(SensitiveTextCipher.class, PersistenceConfigurationTest::cipher)
                .withPropertyValues(
                        "spring.datasource.url=jdbc:sqlite:" + databaseFile.toAbsolutePath(),
                        "spring.datasource.driver-class-name=org.sqlite.JDBC",
                        "agentscope.state.context-keep-messages=2")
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

    @Test
    void missingSchemaShouldFailFastWithInitializationHint() {
        Path databaseFile = tempDir.resolve("missing-schema.db");
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class))
                .withUserConfiguration(PersistenceConfiguration.class)
                .withBean(PermissionContextState.class,
                        () -> TestPermissionPolicy.create(PermissionMode.DEFAULT, tempDir))
                .withBean(SensitiveTextCipher.class, PersistenceConfigurationTest::cipher)
                .withPropertyValues(
                        "spring.datasource.url=jdbc:sqlite:" + databaseFile.toAbsolutePath(),
                        "spring.datasource.driver-class-name=org.sqlite.JDBC")
                .run(context -> {
                    // 未执行初始化脚本时启动失败，并提示先执行 db/schema-*.sql
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasStackTraceContaining("schema-*.sql");
                });
    }

    @Test
    void missingRunOrMessageTableShouldFailFastWithTableNameAndHint() throws Exception {
        // 仅缺失 agent_run：启动校验必须明确报出表名与初始化脚本提示
        Path missingRunDb = tempDir.resolve("missing-run.db");
        initSchema(missingRunDb);
        SQLiteDataSource runDataSource = new SQLiteDataSource();
        runDataSource.setUrl("jdbc:sqlite:" + missingRunDb.toAbsolutePath());
        try (Connection connection = runDataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("DROP TABLE agent_run");
        }
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class))
                .withUserConfiguration(PersistenceConfiguration.class)
                .withBean(PermissionContextState.class,
                        () -> TestPermissionPolicy.create(PermissionMode.DEFAULT, tempDir))
                .withBean(SensitiveTextCipher.class, PersistenceConfigurationTest::cipher)
                .withPropertyValues(
                        "spring.datasource.url=jdbc:sqlite:" + missingRunDb.toAbsolutePath(),
                        "spring.datasource.driver-class-name=org.sqlite.JDBC")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasStackTraceContaining("agent_run")
                            .hasStackTraceContaining("schema-*.sql");
                });

        // 仅缺失 conversation_message：同样快速失败并提示
        Path missingMessageDb = tempDir.resolve("missing-message.db");
        initSchema(missingMessageDb);
        SQLiteDataSource messageDataSource = new SQLiteDataSource();
        messageDataSource.setUrl("jdbc:sqlite:" + missingMessageDb.toAbsolutePath());
        try (Connection connection = messageDataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("DROP TABLE conversation_message");
        }
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class))
                .withUserConfiguration(PersistenceConfiguration.class)
                .withBean(PermissionContextState.class,
                        () -> TestPermissionPolicy.create(PermissionMode.DEFAULT, tempDir))
                .withBean(SensitiveTextCipher.class, PersistenceConfigurationTest::cipher)
                .withPropertyValues(
                        "spring.datasource.url=jdbc:sqlite:" + missingMessageDb.toAbsolutePath(),
                        "spring.datasource.driver-class-name=org.sqlite.JDBC")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasStackTraceContaining("conversation_message")
                            .hasStackTraceContaining("schema-*.sql");
                });
    }

    @Test
    void schemaSqliteShouldBeRepeatable() throws Exception {
        Path databaseFile = tempDir.resolve("repeatable.db");
        initSchema(databaseFile);
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + databaseFile.toAbsolutePath());
        // 第二次执行同一脚本必须全部幂等成功（DDL 全部使用 IF NOT EXISTS）
        SqlScriptRunner.execute(dataSource, "db/schema-sqlite.sql");
    }
}
