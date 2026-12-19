package org.example.scaffold.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.agentscope.core.permission.PermissionBehavior;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionMode;
import io.agentscope.core.permission.PermissionRule;
import io.agentscope.core.state.AgentState;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.core.state.State;
import io.agentscope.core.state.VersionedState;
import io.agentscope.extensions.jdbc.dialect.AbstractJdbcDialect;
import io.agentscope.extensions.jdbc.dialect.vendor.SqliteDialect;
import io.agentscope.extensions.jdbc.state.JdbcAgentStateStore;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.sqlite.SQLiteDataSource;

/**
 * SQLite 持久化测试：覆盖 AgentStateStore、权限状态存储以及二者组合后的重启恢复。
 */
class SqlitePersistenceTest {

    @TempDir
    Path tempDir;

    private SQLiteDataSource dataSource() {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + tempDir.resolve("agentscope-test.db").toAbsolutePath());
        // 与部署方一致：应用不自动建表，测试库先执行 db/schema-sqlite.sql 初始化。
        SqlScriptRunner.execute(dataSource, "db/schema-sqlite.sql");
        return dataSource;
    }

    private JdbcAgentStateStore jdbcStateStore(SQLiteDataSource dataSource) {
        AbstractJdbcDialect dialect = AbstractJdbcDialect.from(dataSource)
                .autoCreateTable(false)
                .build();
        return new JdbcAgentStateStore(dataSource, dialect, false);
    }

    @Test
    void jdbcDialectShouldBeAutoDetectedByOfficialExtension() {
        SQLiteDataSource dataSource = dataSource();
        AbstractJdbcDialect dialect = AbstractJdbcDialect.from(dataSource)
                .autoCreateTable(false)
                .build();
        assertInstanceOf(SqliteDialect.class, dialect);
        assertEquals("agentscope_sessions", dialect.sessionStateTableName());
    }

    @Test
    void jdbcAgentStateStoreShouldCrudWithVersioning() {
        SQLiteDataSource dataSource = dataSource();
        JdbcAgentStateStore store = jdbcStateStore(dataSource);
        assertTrue(store.supportsVersioning());

        VersionedState<AgentState> absent =
                store.getVersioned("u1", "s1", "agent_state", AgentState.class);
        assertFalse(absent.isPresent());
        assertEquals(0L, absent.version());

        AgentState state = AgentState.builder()
                .userId("u1")
                .sessionId("s1")
                .summary("first")
                .build();
        long v1 = store.saveIfVersion("u1", "s1", "agent_state", state, 0L);
        assertEquals(1L, v1);

        VersionedState<AgentState> loaded =
                store.getVersioned("u1", "s1", "agent_state", AgentState.class);
        assertTrue(loaded.isPresent());
        assertEquals(1L, loaded.version());
        assertEquals("first", loaded.value().getSummary());

        // 按版本更新成功
        state.setSummary("second");
        long v2 = store.saveIfVersion("u1", "s1", "agent_state", state, v1);
        assertEquals(2L, v2);

        // 使用过期版本更新失败（CAS 冲突）
        state.setSummary("stale-write");
        long conflict = store.saveIfVersion("u1", "s1", "agent_state", state, v1);
        assertEquals(AgentStateStore.UNVERSIONED, conflict);
        assertEquals("second",
                store.get("u1", "s1", "agent_state", AgentState.class).orElseThrow().getSummary());

        // 无条件覆盖：版本继续递增
        state.setSummary("third");
        store.save("u1", "s1", "agent_state", state);
        assertEquals("third", store.get("u1", "s1", "agent_state", AgentState.class)
                .orElseThrow().getSummary());
        assertEquals(3L,
                store.getVersioned("u1", "s1", "agent_state", AgentState.class).version());

        // 列表状态整体替换
        List<State> firstList = List.of(
                AgentState.builder().userId("u1").sessionId("item-1").summary("a").build(),
                AgentState.builder().userId("u1").sessionId("item-2").summary("b").build());
        store.save("u1", "s1", "message_list", firstList);
        List<AgentState> loadedList =
                store.getList("u1", "s1", "message_list", AgentState.class);
        assertEquals(2, loadedList.size());
        assertEquals("item-1", loadedList.get(0).getSessionId());

        store.save("u1", "s1", "message_list",
                List.of(AgentState.builder().userId("u1").sessionId("item-3").summary("c").build()));
        assertEquals(1, store.getList("u1", "s1", "message_list", AgentState.class).size());

        // 会话存在性、列表与删除
        assertTrue(store.exists("u1", "s1"));
        Set<String> sessions = store.listSessionIds("u1");
        assertTrue(sessions.contains("s1"));
        assertFalse(store.listSessionIds("other-user").contains("s1"));

        // 匿名用户隔离在统一命名空间
        store.save(null, "anon-session", "agent_state",
                AgentState.builder().sessionId("anon-session").summary("anon").build());
        assertTrue(store.exists("", "anon-session"));
        assertTrue(store.exists("__anon__", "anon-session"));
        assertTrue(store.listSessionIds(null).contains("anon-session"));

        store.delete("u1", "s1");
        assertFalse(store.exists("u1", "s1"));
        assertFalse(store.get("u1", "s1", "agent_state", AgentState.class).isPresent());
    }

    @Test
    void jdbcPermissionStateStoreShouldPersistPermissionContext() {
        SQLiteDataSource dataSource = dataSource();
        JdbcPermissionStateStore store = new JdbcPermissionStateStore(dataSource);
        Path projectDir = tempDir.resolve("project");

        PermissionContextState permission =
                TestPermissionPolicy.create(PermissionMode.DEFAULT, projectDir);
        store.save("u1", "s1", permission);

        Optional<PermissionContextState> loaded = store.find("u1", "s1");
        assertTrue(loaded.isPresent());
        assertEquals(PermissionMode.DEFAULT, loaded.get().getMode());
        assertTrue(loaded.get().getAllowRules().containsKey("calculate"));
        assertTrue(loaded.get().getAskRules().containsKey("delete_note"));
        assertTrue(loaded.get().getWorkingDirectories().containsKey(projectDir.toString()));

        // 保存权限模式变化
        PermissionContextState bypass = loaded.get().withMode(PermissionMode.BYPASS);
        store.save("u1", "s1", bypass);
        assertEquals(PermissionMode.BYPASS, store.find("u1", "s1").orElseThrow().getMode());

        assertTrue(store.exists("u1", "s1"));
        assertTrue(store.listSessionIds("u1").contains("s1"));
        store.delete("u1", "s1");
        assertFalse(store.exists("u1", "s1"));
        assertFalse(store.find("u1", "s1").isPresent());
    }

    @Test
    void permissionAwareStoreShouldSeedDefaultsAndRestorePermissionAfterRestart() {
        SQLiteDataSource dataSource = dataSource();
        Path projectDir = tempDir.resolve("project");
        PermissionContextState defaultPermission =
                TestPermissionPolicy.create(PermissionMode.DEFAULT, projectDir);

        JdbcAgentStateStore jdbcStateStore = jdbcStateStore(dataSource);
        JdbcPermissionStateStore permissionStore = new JdbcPermissionStateStore(dataSource);
        PermissionAwareAgentStateStore store = new PermissionAwareAgentStateStore(
                jdbcStateStore, permissionStore, defaultPermission);

        // 新会话：使用默认权限模板初始化，版本为 0（尚未插入数据库）
        VersionedState<AgentState> fresh =
                store.getVersioned("u1", "s1", "agent_state", AgentState.class);
        assertTrue(fresh.isPresent());
        assertEquals(0L, fresh.version());
        assertEquals(PermissionMode.DEFAULT, fresh.value().getPermissionContext().getMode());

        // 切换模式并追加 HITL 接受的规则后保存 AgentState
        AgentState state = fresh.value();
        PermissionContextState updated = state.getPermissionContext()
                .withMode(PermissionMode.BYPASS)
                .withAddedRules(List.of(new PermissionRule(
                        "delete_note", null, PermissionBehavior.ALLOW, "user-confirm")));
        state.setPermissionContext(updated);
        long version = store.saveIfVersion("u1", "s1", "agent_state", state, fresh.version());
        assertEquals(1L, version);

        // 权限表已同步保存
        PermissionContextState persisted = permissionStore.find("u1", "s1").orElseThrow();
        assertEquals(PermissionMode.BYPASS, persisted.getMode());
        assertNotNull(persisted.getAllowRules().get("delete_note"));

        // 模拟应用重启：重新创建 store 与权限存储，仍能恢复数据库中的权限模式与规则
        JdbcAgentStateStore restartedStateStore = jdbcStateStore(dataSource);
        JdbcPermissionStateStore restartedPermissionStore =
                new JdbcPermissionStateStore(dataSource);
        PermissionAwareAgentStateStore restartedStore = new PermissionAwareAgentStateStore(
                restartedStateStore,
                restartedPermissionStore,
                TestPermissionPolicy.create(PermissionMode.DEFAULT, projectDir));

        VersionedState<AgentState> reloaded =
                restartedStore.getVersioned("u1", "s1", "agent_state", AgentState.class);
        assertTrue(reloaded.isPresent());
        assertEquals(1L, reloaded.version());
        assertEquals(PermissionMode.BYPASS, reloaded.value().getPermissionContext().getMode());
        assertTrue(reloaded.value().getPermissionContext()
                .getAllowRules().containsKey("delete_note"));

        // 另一个新会话仍使用默认模板，不受旧会话权限影响
        AgentState anotherSession = restartedStore
                .getVersioned("u1", "s2", "agent_state", AgentState.class)
                .value();
        assertEquals(PermissionMode.DEFAULT,
                anotherSession.getPermissionContext().getMode());

        // 删除会话时权限表记录同步清理
        restartedStore.delete("u1", "s1");
        assertFalse(restartedPermissionStore.exists("u1", "s1"));
    }

    @Test
    void legacyAgentStateWithoutPermissionShouldBeSeededWithDefaultPermission() {
        SQLiteDataSource dataSource = dataSource();
        Path projectDir = tempDir.resolve("project");
        PermissionContextState defaultPermission =
                TestPermissionPolicy.create(PermissionMode.DEFAULT, projectDir);

        // 模拟历史数据：只有 agent_state，且 permissionContext 为空
        JdbcAgentStateStore rawStateStore = jdbcStateStore(dataSource);
        rawStateStore.save("u1", "legacy", "agent_state",
                AgentState.builder().userId("u1").sessionId("legacy").summary("old").build());

        JdbcPermissionStateStore permissionStore = new JdbcPermissionStateStore(dataSource);
        PermissionAwareAgentStateStore store = new PermissionAwareAgentStateStore(
                jdbcStateStore(dataSource), permissionStore, defaultPermission);

        VersionedState<AgentState> loaded =
                store.getVersioned("u1", "legacy", "agent_state", AgentState.class);
        assertTrue(loaded.isPresent());
        assertEquals("old", loaded.value().getSummary());
        assertNotNull(loaded.value().getPermissionContext());
        assertEquals(PermissionMode.DEFAULT, loaded.value().getPermissionContext().getMode());

        // 默认权限已补写到权限表，后续读取保持一致
        PermissionContextState persisted = permissionStore.find("u1", "legacy").orElseThrow();
        assertEquals(PermissionMode.DEFAULT, persisted.getMode());
        assertTrue(persisted.getAllowRules().containsKey("calculate"));
    }

    @Test
    void legacyUserKeySchemaShouldFailFastWithMigrationHint() throws Exception {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + tempDir.resolve("legacy.db").toAbsolutePath());
        // 模拟旧版本建表语句：主键列仍为 user_key
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TABLE agentscope_permission_state (
                      user_key        VARCHAR(191) NOT NULL,
                      session_id      VARCHAR(191) NOT NULL,
                      mode            VARCHAR(32)  NOT NULL,
                      permission_data TEXT         NOT NULL,
                      updated_at      BIGINT       NOT NULL,
                      PRIMARY KEY (user_key, session_id)
                    )
                    """);
            statement.execute("""
                    INSERT INTO agentscope_permission_state
                        (user_key, session_id, mode, permission_data, updated_at)
                    VALUES ('u1', 's-legacy', 'DEFAULT', '{}', 0)
                    """);
        }

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> new JdbcPermissionStateStore(dataSource));
        assertTrue(error.getMessage().contains("user_key"));
        assertTrue(error.getMessage().contains("migration-*-user-key-to-user-id.sql"));

        // 执行迁移脚本后表结构升级为当前版本，旧数据保留
        SqlScriptRunner.execute(dataSource, "db/migration-sqlite-user-key-to-user-id.sql");
        JdbcPermissionStateStore migratedStore = new JdbcPermissionStateStore(dataSource);
        assertTrue(migratedStore.exists("u1", "s-legacy"));
    }
}
