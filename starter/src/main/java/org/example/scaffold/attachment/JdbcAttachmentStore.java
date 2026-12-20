package org.example.scaffold.attachment;

import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 附件元数据的 JDBC 实现：表 {@code agentscope_attachment}。
 *
 * <p>构造时校验表存在，缺表快速失败并给出初始化提示（与其它持久化组件保持一致）。
 */
public class JdbcAttachmentStore implements AttachmentStore {

    private static final String SCHEMA_HINT =
            "请先执行 starter/src/main/resources/db/schema-*.sql 初始化数据库表（见 README「数据库初始化」）";

    private static final String COLUMNS =
            "attachment_id, user_id, session_id, original_name, media_type, size, strategy, storage_key, created_at";

    private static final String INSERT =
            "INSERT INTO agentscope_attachment (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String SELECT_ONE =
            "SELECT " + COLUMNS + " FROM agentscope_attachment WHERE attachment_id = ?";

    private static final String DELETE = "DELETE FROM agentscope_attachment WHERE attachment_id = ?";

    private static final String PROBE = "SELECT attachment_id FROM agentscope_attachment WHERE 1 = 0";

    private final JdbcTemplate jdbcTemplate;

    /**
     * 创建存储并校验表结构。
     *
     * @param jdbcTemplate JDBC 模板
     */
    public JdbcAttachmentStore(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        verifyTable();
    }

    @Override
    public void insert(AttachmentRecord record) {
        jdbcTemplate.update(
                INSERT,
                record.attachmentId(),
                record.userId(),
                record.sessionId(),
                record.originalName(),
                record.mediaType(),
                record.size(),
                record.strategy(),
                record.storageKey(),
                record.createdAt());
    }

    @Override
    public Optional<AttachmentRecord> findById(String attachmentId) {
        List<AttachmentRecord> rows = jdbcTemplate.query(SELECT_ONE, (rs, rowNum) -> new AttachmentRecord(
                rs.getString("attachment_id"),
                rs.getString("user_id"),
                rs.getString("session_id"),
                rs.getString("original_name"),
                rs.getString("media_type"),
                rs.getLong("size"),
                rs.getString("strategy"),
                rs.getString("storage_key"),
                rs.getLong("created_at")), attachmentId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public void delete(String attachmentId) {
        jdbcTemplate.update(DELETE, attachmentId);
    }

    /** 缺表时快速失败，避免运行期才暴露 SQL 错误。 */
    private void verifyTable() {
        try {
            jdbcTemplate.query(PROBE, (rs, rowNum) -> rs.getString(1));
        } catch (RuntimeException e) {
            throw new IllegalStateException("附件表 agentscope_attachment 不可用。" + SCHEMA_HINT, e);
        }
    }
}
