package org.example.scaffold.model.persistence;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.List;
import java.util.Optional;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 模型默认配置（固定主键 {@code id=1}）的 JDBC 实现，跨 SQLite / MySQL / PostgreSQL / H2。
 *
 * <p>约定：SQL 集中在 {@link ModelConfigSql}；写入在事务内先 UPDATE 再 INSERT；
 * 构造时校验表存在，缺失时快速失败并提示执行初始化脚本；只存取密文，不接触明文 Key。
 */
public class JdbcModelConfigStore implements ModelConfigStore {

    private static final String SCHEMA_HINT =
            "请先执行 starter/src/main/resources/db/schema-*.sql 初始化数据库表（见 README「数据库初始化」）";

    /** 行映射：布尔列兼容不同数据库的 0/1 与 NULL 语义。 */
    private static final RowMapper<StoredModelConfig> ROW_MAPPER = (rs, rowNum) ->
            new StoredModelConfig(
                    rs.getString("provider"),
                    rs.getString("model_name"),
                    rs.getString("base_url"),
                    rs.getString("api_key_encrypted"),
                    readNullableBoolean(rs, "stream"),
                    rs.getInt("enabled") != 0,
                    rs.getLong("updated_at"),
                    rs.getString("updated_by"));

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;

    public JdbcModelConfigStore(
            JdbcTemplate jdbcTemplate, PlatformTransactionManager transactionManager) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        verifyTable();
    }

    /** 启动校验模型配置表存在，避免运行期才发现缺表。 */
    private void verifyTable() {
        try {
            jdbcTemplate.query(ModelConfigSql.PROBE, rs -> null);
        } catch (DataAccessException e) {
            throw new IllegalStateException(
                    "模型配置表未初始化: " + ModelConfigSql.TABLE_NAME + "。" + SCHEMA_HINT, e);
        }
    }

    @Override
    public Optional<StoredModelConfig> findDefault() {
        try {
            List<StoredModelConfig> rows = jdbcTemplate.query(
                    ModelConfigSql.SELECT_DEFAULT, ROW_MAPPER, ModelConfigSql.DEFAULT_CONFIG_ID);
            return rows.stream().findFirst();
        } catch (DataAccessException e) {
            throw new IllegalStateException("读取模型配置失败", e);
        }
    }

    @Override
    public void saveDefault(StoredModelConfig config) {
        if (config == null) {
            throw new IllegalArgumentException("模型配置不能为空");
        }
        long updatedAt = config.updatedAt() > 0 ? config.updatedAt() : System.currentTimeMillis();
        try {
            transactionTemplate.executeWithoutResult(status -> {
                int updated = jdbcTemplate.update(
                        ModelConfigSql.UPDATE_DEFAULT,
                        ps -> {
                            bindConfig(ps, config, updatedAt, 1);
                            ps.setInt(9, ModelConfigSql.DEFAULT_CONFIG_ID);
                        });
                if (updated == 0) {
                    jdbcTemplate.update(
                            ModelConfigSql.INSERT_DEFAULT,
                            ps -> {
                                ps.setInt(1, ModelConfigSql.DEFAULT_CONFIG_ID);
                                bindConfig(ps, config, updatedAt, 2);
                            });
                }
            });
        } catch (DataAccessException e) {
            throw new IllegalStateException("保存模型配置失败", e);
        }
    }

    @Override
    public void deleteDefault() {
        try {
            jdbcTemplate.update(ModelConfigSql.DELETE_DEFAULT, ModelConfigSql.DEFAULT_CONFIG_ID);
        } catch (DataAccessException e) {
            throw new IllegalStateException("删除模型配置失败", e);
        }
    }

    /** 按 SQL 占位符顺序绑定配置列（不含主键）。 */
    private static void bindConfig(
            PreparedStatement ps, StoredModelConfig config, long updatedAt, int offset)
            throws SQLException {
        ps.setString(offset, config.provider());
        ps.setString(offset + 1, config.modelName());
        ps.setString(offset + 2, config.baseUrl());
        ps.setString(offset + 3, config.apiKeyEncrypted());
        if (config.stream() == null) {
            ps.setNull(offset + 4, Types.INTEGER);
        } else {
            ps.setInt(offset + 4, config.stream() ? 1 : 0);
        }
        ps.setInt(offset + 5, config.enabled() ? 1 : 0);
        ps.setLong(offset + 6, updatedAt);
        ps.setString(offset + 7, config.updatedBy());
    }

    private static Boolean readNullableBoolean(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value != 0;
    }
}
