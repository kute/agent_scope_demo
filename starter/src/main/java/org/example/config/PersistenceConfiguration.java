package org.example.config;

import com.zaxxer.hikari.HikariDataSource;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.extensions.jdbc.dialect.AbstractJdbcDialect;
import io.agentscope.extensions.jdbc.state.JdbcAgentStateStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.sql.DataSource;
import org.example.persistence.JdbcPermissionStateStore;
import org.example.persistence.PermissionAwareAgentStateStore;
import org.example.persistence.PermissionStateStore;
import org.example.persistence.TrimmingAgentStateStore;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 数据库持久化装配：AgentState 与权限状态统一落库（默认 SQLite，支持多数据库）。
 *
 * <p>直接使用 AgentScope 官方 JDBC 扩展的 {@link JdbcAgentStateStore} 持有 {@link DataSource} 落库。
 * 通过官方 {@code agentscope-extensions-jdbc} 的方言 SPI 自动识别 SQLite / MySQL / PostgreSQL / H2，
 * 默认使用 SQLite，切换数据库只需修改数据源配置并引入对应驱动依赖。
 *
 * <p>切换数据库只需修改 {@code application.yml} 中的 {@code spring.datasource.*}：
 * <ul>
 *   <li>默认：SQLite，{@code jdbc:sqlite:.agentscope/agentscope.db}，启动时自动创建目录与数据表；</li>
 *   <li>MySQL / PostgreSQL / H2：替换 {@code url}、{@code driver-class-name}、{@code username}、
 *       {@code password}，并引入对应 JDBC 驱动依赖。</li>
 * </ul>
 *
 * <p>表结构：
 * <ul>
 *   <li>{@code agentscope_sessions}：官方 JDBC 扩展自动建表，保存 {@code AgentState} 等状态 JSON，
 *       带 version 列支持乐观并发（CAS）；</li>
 *   <li>{@code agentscope_permission_state}：按 (userId, sessionId) 保存权限模式、规则与工作目录 JSON。</li>
 * </ul>
 *
 * <p>AgentState 落库链路：{@code JdbcAgentStateStore -> TrimmingAgentStateStore -> PermissionAwareAgentStateStore}。
 * 落库前按 {@code demo.agent-state.context-keep-messages} 裁剪上下文。
 */
@Configuration
@EnableConfigurationProperties(AgentStateProperties.class)
public class PersistenceConfiguration {

    /**
     * 自定义 DataSource：在 HikariCP 建立连接前准备 SQLite 数据库文件所在目录，
     * 并对 SQLite 使用单连接池，避免多连接并发写入触发 SQLITE_BUSY。
     */
    @Bean
    public DataSource dataSource(DataSourceProperties properties) {
        String url = properties.getUrl();
        boolean sqlite = url != null && url.startsWith("jdbc:sqlite:");
        if (sqlite) {
            if (properties.getDriverClassName() == null
                    || properties.getDriverClassName().isBlank()) {
                properties.setDriverClassName("org.sqlite.JDBC");
            }
            prepareSqliteDirectory(url);
        }
        HikariDataSource dataSource = properties.initializeDataSourceBuilder()
                .type(HikariDataSource.class)
                .build();
        if (sqlite) {
            dataSource.setMaximumPoolSize(1);
            dataSource.setMinimumIdle(1);
        }
        return dataSource;
    }

    /**
     * 权限状态的 JDBC 存储实现（独立表 {@code agentscope_permission_state}，建表在构造函数中完成）。
     */
    @Bean
    public PermissionStateStore permissionStateStore(DataSource dataSource) {
        return new JdbcPermissionStateStore(dataSource);
    }

    /**
     * 暴露给 AgentScope 的 {@link AgentStateStore} Bean：
     * <ol>
     *   <li>通过官方 {@link AbstractJdbcDialect} 的 SPI 自动探测数据库方言（SQLite / MySQL /
     *       PostgreSQL / H2）；</li>
     *   <li>用官方 {@link JdbcAgentStateStore} 持久化 AgentState（自动创建 {@code agentscope_sessions} 表）；</li>
     *   <li>用 {@link TrimmingAgentStateStore} 在落库前裁剪上下文，避免状态 JSON 无限膨胀；</li>
     *   <li>用 {@link PermissionAwareAgentStateStore} 把 AgentState 存储与权限状态存储组合起来，
     *       实现新会话注入默认权限、已有会话以数据库权限为准、权限变更自动落库。</li>
     * </ol>
     */
    @Bean
    public AgentStateStore agentStateStore(
            DataSource dataSource,
            PermissionStateStore permissionStateStore,
            PermissionContextState defaultPermission,
            AgentStateProperties stateProperties) {
        AbstractJdbcDialect dialect = AbstractJdbcDialect.from(dataSource)
                // 关闭 builder 的自动建表，只让 JdbcAgentStateStore 创建会话状态表，
                // 避免顺带创建本示例未使用的 store / snapshot 表。
                .autoCreateTable(false)
                .build();
        JdbcAgentStateStore jdbcAgentStateStore =
                new JdbcAgentStateStore(dataSource, dialect, true);
        AgentStateStore trimmingStore = new TrimmingAgentStateStore(
                jdbcAgentStateStore, stateProperties.getContextKeepMessages());
        System.out.println("[persistence] 数据库方言=" + dialect.getClass().getSimpleName()
                + "，状态表=" + dialect.sessionStateTableName()
                + "，权限表=" + JdbcPermissionStateStore.TABLE_NAME
                + "，落库保留消息数=" + stateProperties.getContextKeepMessages());
        return new PermissionAwareAgentStateStore(
                trimmingStore, permissionStateStore, defaultPermission);
    }

    /** 将 {@code jdbc:sqlite:<path>} 中的数据库文件目录提前创建好。 */
    private static void prepareSqliteDirectory(String url) {
        if (url.contains(":memory:") || url.contains("mode=memory")) {
            return;
        }
        String rawPath = url.substring("jdbc:sqlite:".length());
        int queryIndex = rawPath.indexOf('?');
        if (queryIndex >= 0) {
            rawPath = rawPath.substring(0, queryIndex);
        }
        if (rawPath.startsWith("file:")) {
            rawPath = rawPath.substring("file:".length());
        }
        if (rawPath.isBlank()) {
            return;
        }
        Path parent = Path.of(rawPath).toAbsolutePath().normalize().getParent();
        if (parent != null) {
            try {
                Files.createDirectories(parent);
            } catch (IOException e) {
                throw new IllegalStateException("创建 SQLite 数据库目录失败: " + parent, e);
            }
        }
    }
}
