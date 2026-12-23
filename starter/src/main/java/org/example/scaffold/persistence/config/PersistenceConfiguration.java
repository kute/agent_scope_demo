package org.example.scaffold.persistence.config;

import com.zaxxer.hikari.HikariDataSource;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionMode;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.extensions.jdbc.dialect.AbstractJdbcDialect;
import io.agentscope.extensions.jdbc.state.JdbcAgentStateStore;
import io.agentscope.extensions.redis.state.RedisAgentStateStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.sql.DataSource;

import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.common.crypto.SensitiveTextCipher;
import org.example.scaffold.persistence.PermissionSql;
import org.example.scaffold.persistence.message.ConversationMessageStore;
import org.example.scaffold.persistence.message.JdbcConversationMessageStore;
import org.example.scaffold.persistence.message.MessageSql;
import org.example.scaffold.persistence.run.AgentRunSql;
import org.example.scaffold.persistence.run.AgentRunStore;
import org.example.scaffold.persistence.run.JdbcAgentRunStore;
import org.example.scaffold.persistence.session.ChatSessionStore;
import org.example.scaffold.persistence.session.JdbcChatSessionStore;
import org.example.scaffold.properties.AgentStateProperties;
import org.example.scaffold.properties.ScaffoldRedisProperties;
import org.example.scaffold.persistence.JdbcPermissionStateStore;
import org.example.scaffold.persistence.PermissionAwareAgentStateStore;
import org.example.scaffold.persistence.PermissionStateStore;
import org.example.scaffold.state.TrimmingAgentStateStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import redis.clients.jedis.JedisPooled;

/**
 * 应用装配层：把数据库持久化组件（{@code org.example.scaffold.persistence}）装配成 Spring Bean。
 *
 * <p>职责边界：
 * <ul>
 *   <li><b>脚手架层</b>（{@code org.example.scaffold.*}）：通用的状态存储、权限存储、SQL 常量，
 *       不包含任何演示业务规则；</li>
 *   <li><b>装配层</b>（本类）：读取 {@code spring.datasource.*} 与 {@code demo.*} 配置，
 *       把脚手架组件与演示层的默认权限策略组合起来；</li>
 *   <li><b>数据库初始化</b>：建表语句在 {@code resources/db/schema-*.sql}，由部署方执行，
 *       应用启动时只校验表是否存在，不自动建表。</li>
 * </ul>
 *
 * <p>AgentState 落库链路：{@code JdbcAgentStateStore -> TrimmingAgentStateStore -> PermissionAwareAgentStateStore}。
 * 落库前按 {@code agentscope.state.context-keep-messages} 裁剪上下文。
 */
@Slf4j
@Configuration
@EnableConfigurationProperties(AgentStateProperties.class)
public class PersistenceConfiguration {

    /** 初始化脚本提示，仅用于异常信息。 */
    private static final String SCHEMA_HINT =
            "请先执行 starter/src/main/resources/db/schema-*.sql 初始化数据库表（见 README「数据库初始化」）";

    /**
     * 自定义 DataSource：在 HikariCP 建立连接前准备 SQLite 数据库文件所在目录，
     * 并对 SQLite 使用单连接池，避免多连接并发写入触发 SQLITE_BUSY。
     *
     * <p>数据库连接参数全部来自 {@code spring.datasource.*}，切换数据库只需改配置并引入对应驱动。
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
     * 权限状态存储（表 {@code agentscope_permission_state}）。
     *
     * <p>建表由 {@code db/schema-*.sql} 完成，Store 构造时仅校验表是否存在。
     */
    @Bean
    public PermissionStateStore permissionStateStore(DataSource dataSource) {
        return new JdbcPermissionStateStore(dataSource);
    }

    /**
     * run 状态存储（表 {@code agent_run}，数据库是 run 生命周期的事实源）。
     *
     * <p>构造时校验表存在，缺表在启动阶段快速失败并提示执行初始化脚本。
     */
    @Bean
    public AgentRunStore agentRunStore(DataSource dataSource) {
        AgentRunStore store = new JdbcAgentRunStore(new JdbcTemplate(dataSource));
        log.info("[persistence] run 状态存储初始化完成：table={}", AgentRunSql.TABLE_NAME);
        return store;
    }

    /**
     * 会话消息存储（表 {@code conversation_message}，正文经 {@link SensitiveTextCipher} 加解密）。
     *
     * <p>构造时校验表存在；未配置加解密密钥时仍可启动，但首次读写密文会快速失败并提示注入密钥。
     */
    @Bean
    public ConversationMessageStore conversationMessageStore(
            DataSource dataSource, SensitiveTextCipher sensitiveTextCipher) {
        ConversationMessageStore store =
                new JdbcConversationMessageStore(new JdbcTemplate(dataSource), sensitiveTextCipher);
        log.info("[persistence] 会话消息存储初始化完成：table={}", MessageSql.TABLE_NAME);
        return store;
    }

    /**
     * 会话存储（由 {@code agent_run} 聚合会话列表，标题取 {@code conversation_message} 最早用户消息）。
     *
     * <p>构造时校验 run 表与消息表存在，缺表在启动阶段快速失败并提示执行初始化脚本。
     */
    @Bean
    public ChatSessionStore chatSessionStore(
            DataSource dataSource, SensitiveTextCipher sensitiveTextCipher) {
        ChatSessionStore store =
                new JdbcChatSessionStore(new JdbcTemplate(dataSource), sensitiveTextCipher);
        log.info("[persistence] 会话存储初始化完成：tables={}/{}",
                AgentRunSql.TABLE_NAME, MessageSql.TABLE_NAME);
        return store;
    }

    /**
     * 暴露给 AgentScope 的 {@link AgentStateStore} Bean。
     *
     * <p>组装顺序：官方 JDBC 存储 → 落库裁剪 → 权限感知装饰器。说明：
     * <ol>
     *   <li>官方 {@link AbstractJdbcDialect} 通过 SPI 自动探测 SQLite / MySQL / PostgreSQL / H2；</li>
     *   <li>{@link JdbcAgentStateStore} 以 {@code createIfNotExist=false} 创建，只校验
     *       {@code agentscope_sessions} 是否存在，不执行任何 DDL；</li>
     *   <li>默认权限模板由演示层提供（{@link PermissionContextState} Bean）；
     *       若未提供，则使用“空规则 + DEFAULT 模式”的中性模板，脚手架层不内置演示规则。</li>
     * </ol>
     */
    @Bean
    public AgentStateStore agentStateStore(
            DataSource dataSource,
            PermissionStateStore permissionStateStore,
            ObjectProvider<PermissionContextState> defaultPermissionProvider,
            AgentStateProperties stateProperties,
            ObjectProvider<JedisPooled> jedisProvider,
            ObjectProvider<ScaffoldRedisProperties> redisPropertiesProvider) {
        AgentStateStore delegate = resolveAgentStateStore(
                dataSource, stateProperties, jedisProvider, redisPropertiesProvider);
        AgentStateStore trimmingStore = new TrimmingAgentStateStore(
                delegate, stateProperties.getContextKeepMessages());
        PermissionContextState defaultPermission = defaultPermissionProvider.getIfAvailable(
                () -> PermissionContextState.builder().mode(PermissionMode.DEFAULT).build());
        log.info("[persistence] 状态存储={}，权限表={}，run 表={}，消息表={}，落库保留消息数={}",
                delegate.getClass().getSimpleName(),
                PermissionSql.TABLE_NAME,
                AgentRunSql.TABLE_NAME,
                MessageSql.TABLE_NAME,
                stateProperties.getContextKeepMessages());
        return new PermissionAwareAgentStateStore(
                trimmingStore, permissionStateStore, defaultPermission);
    }

    /**
     * 按配置选择 AgentState 底层存储：{@code jdbc}（默认）或 {@code redis}。
     *
     * <p>JDBC 模式仍执行表存在校验且不自动建表；Redis 模式需要启用 {@code agentscope.redis.enabled}
     * 并提供可用客户端，缺失时启动快速失败。
     */
    private AgentStateStore resolveAgentStateStore(
            DataSource dataSource,
            AgentStateProperties stateProperties,
            ObjectProvider<JedisPooled> jedisProvider,
            ObjectProvider<ScaffoldRedisProperties> redisPropertiesProvider) {
        if ("redis".equalsIgnoreCase(stateProperties.getStore())) {
            JedisPooled jedis = jedisProvider.getIfAvailable();
            ScaffoldRedisProperties redis = redisPropertiesProvider.getIfAvailable();
            if (jedis == null || redis == null || !redis.isEnabled()) {
                throw new IllegalStateException(
                        "agentscope.state.store=redis 需要先启用 agentscope.redis.enabled=true 并配置可用 Redis");
            }
            String basePrefix = redis.getKeyPrefix() == null ? "" : redis.getKeyPrefix();
            String keyPrefix = basePrefix.endsWith(":") ? basePrefix + "session:" : basePrefix + ":session:";
            RedisAgentStateStore.KeyLayoutVersion layout =
                    RedisAgentStateStore.KeyLayoutVersion.valueOf(redis.getKeyLayoutVersion());
            log.info("[persistence] AgentState 使用 Redis 存储：keyPrefix={}，keyLayout={}", keyPrefix, layout);
            return RedisAgentStateStore.builder()
                    .jedisClient(jedis)
                    .keyPrefix(keyPrefix)
                    .keyLayoutVersion(layout)
                    .build();
        }
        AbstractJdbcDialect dialect = AbstractJdbcDialect.from(dataSource)
                // 方言构建阶段同样不建表：所有 DDL 归 db/schema-*.sql 管理。
                .autoCreateTable(false)
                .build();
        try {
            log.info("[persistence] 数据库方言={}，状态表={}",
                    dialect.getClass().getSimpleName(), dialect.sessionStateTableName());
            return new JdbcAgentStateStore(dataSource, dialect, false);
        } catch (RuntimeException e) {
            throw new IllegalStateException(
                    "AgentState 状态表未初始化: " + dialect.sessionStateTableName() + "。" + SCHEMA_HINT,
                    e);
        }
    }

    /** 将 {@code jdbc:sqlite:<path>} 中的数据库文件目录提前创建好（仅目录，不建表）。 */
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
