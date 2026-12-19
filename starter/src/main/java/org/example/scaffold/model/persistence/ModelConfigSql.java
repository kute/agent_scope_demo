package org.example.scaffold.model.persistence;

/**
 * 模型配置表的 SQL 语句集中定义。
 *
 * <p>约定：
 * <ul>
 *   <li>所有 DML 语句集中在本类维护，不在方法内拼接 SQL；</li>
 *   <li>语句统一使用 {@code ?} 占位符，由 {@link java.sql.PreparedStatement} 绑定参数；</li>
 *   <li>建表等 DDL 属于部署期初始化，放在 {@code resources/db/schema-*.sql} 中，由部署方执行。</li>
 * </ul>
 */
public final class ModelConfigSql {

    private ModelConfigSql() {
    }

    /** 模型配置表名。 */
    public static final String TABLE_NAME = "agentscope_model_config";

    /** 单条默认模型配置的固定主键。 */
    public static final int DEFAULT_CONFIG_ID = 1;

    /** 启动时校验模型配置表是否存在：只读、无参数。 */
    public static final String PROBE = """
            SELECT id
              FROM agentscope_model_config
             WHERE 1 = 0
            """;

    /** 读取单条默认模型配置。 */
    public static final String SELECT_DEFAULT = """
            SELECT provider,
                   model_name,
                   base_url,
                   api_key_encrypted,
                   stream,
                   enabled,
                   updated_at,
                   updated_by
              FROM agentscope_model_config
             WHERE id = ?
            """;

    /** 覆盖默认模型配置。 */
    public static final String UPDATE_DEFAULT = """
            UPDATE agentscope_model_config
               SET provider = ?,
                   model_name = ?,
                   base_url = ?,
                   api_key_encrypted = ?,
                   stream = ?,
                   enabled = ?,
                   updated_at = ?,
                   updated_by = ?
             WHERE id = ?
            """;

    /** 新增默认模型配置。 */
    public static final String INSERT_DEFAULT = """
            INSERT INTO agentscope_model_config
                (id, provider, model_name, base_url, api_key_encrypted,
                 stream, enabled, updated_at, updated_by)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    /** 删除默认模型配置（回退到 Spring 配置）。 */
    public static final String DELETE_DEFAULT = """
            DELETE FROM agentscope_model_config
             WHERE id = ?
            """;
}
