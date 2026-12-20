package org.example.scaffold.admin;

import java.util.List;
import java.util.Optional;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 管理后台配置的 JDBC 实现：表 {@code agentscope_admin_config}。
 *
 * <p>构造时校验表存在，缺表快速失败并给出初始化提示（与应用其它持久化组件保持一致）。
 */
public class JdbcAdminConfigStore implements AdminConfigStore {

    private static final String SCHEMA_HINT =
            "请先执行 starter/src/main/resources/db/schema-*.sql 初始化数据库表（见 README「数据库初始化」）";

    private static final String SELECT_ONE =
            "SELECT config_key, config_value, updated_at FROM agentscope_admin_config WHERE config_key = ?";

    private static final String SELECT_ALL =
            "SELECT config_key, config_value, updated_at FROM agentscope_admin_config ORDER BY config_key";

    private static final String UPDATE =
            "UPDATE agentscope_admin_config SET config_value = ?, updated_at = ? WHERE config_key = ?";

    private static final String INSERT =
            "INSERT INTO agentscope_admin_config (config_key, config_value, updated_at) VALUES (?, ?, ?)";

    private static final String DELETE = "DELETE FROM agentscope_admin_config WHERE config_key = ?";

    private static final String PROBE = "SELECT config_key FROM agentscope_admin_config WHERE 1 = 0";

    private final JdbcTemplate jdbcTemplate;

    /**
     * 创建存储并校验表结构。
     *
     * @param jdbcTemplate JDBC 模板
     */
    public JdbcAdminConfigStore(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        verifyTable();
    }

    @Override
    public Optional<String> find(String key) {
        List<Entry> rows = jdbcTemplate.query(
                SELECT_ONE,
                (rs, rowNum) -> new Entry(
                        rs.getString("config_key"), rs.getString("config_value"), rs.getLong("updated_at")),
                key);
        return rows.isEmpty() ? Optional.empty() : Optional.ofNullable(rows.get(0).value());
    }

    @Override
    public List<Entry> findAll() {
        return jdbcTemplate.query(
                SELECT_ALL,
                (rs, rowNum) -> new Entry(
                        rs.getString("config_key"), rs.getString("config_value"), rs.getLong("updated_at")));
    }

    @Override
    public void save(String key, String value) {
        long now = System.currentTimeMillis();
        // 先更新再插入，兼容 SQLite / MySQL / MariaDB（避免依赖方言相关的 UPSERT 语法）。
        int updated = jdbcTemplate.update(UPDATE, value, now, key);
        if (updated == 0) {
            jdbcTemplate.update(INSERT, key, value, now);
        }
    }

    @Override
    public void delete(String key) {
        jdbcTemplate.update(DELETE, key);
    }

    /** 启动校验表存在，避免运行期才发现缺表。 */
    private void verifyTable() {
        try {
            jdbcTemplate.query(PROBE, rs -> null);
        } catch (DataAccessException e) {
            throw new IllegalStateException("管理后台配置表未初始化。" + SCHEMA_HINT, e);
        }
    }
}
