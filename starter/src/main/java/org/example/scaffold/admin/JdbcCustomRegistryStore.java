package org.example.scaffold.admin;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 自定义工具与技能存储的 JDBC 实现：表 {@code agentscope_custom_tool} / {@code agentscope_custom_skill}。
 *
 * <p>构造时校验两张表存在，缺表快速失败并给出初始化提示（与其它持久化组件保持一致）。
 * JSON 字段（入参 Schema、请求头）在读写时由 {@link ObjectMapper} 负责序列化与反序列化，
 * 非法 JSON 降级为空集合并告警，避免单条脏数据导致整个管理页不可用。
 */
@Slf4j
public class JdbcCustomRegistryStore implements CustomRegistryStore {

    private static final String SCHEMA_HINT =
            "请先执行 starter/src/main/resources/db/schema-*.sql 初始化数据库表（见 README「数据库初始化」）";

    private static final String SELECT_TOOLS =
            "SELECT tool_name, description, parameters_json, http_method, url_template, headers_json,"
                    + " timeout_ms, enabled, updated_at FROM agentscope_custom_tool ORDER BY tool_name";

    private static final String SELECT_ENABLED_TOOLS = SELECT_TOOLS.replace(
            " ORDER BY tool_name", " WHERE enabled = 1 ORDER BY tool_name");

    private static final String SELECT_TOOL = SELECT_TOOLS.replace(
            " ORDER BY tool_name", " WHERE tool_name = ?");

    private static final String UPDATE_TOOL =
            "UPDATE agentscope_custom_tool SET description = ?, parameters_json = ?, http_method = ?,"
                    + " url_template = ?, headers_json = ?, timeout_ms = ?, enabled = ?, updated_at = ?"
                    + " WHERE tool_name = ?";

    private static final String INSERT_TOOL =
            "INSERT INTO agentscope_custom_tool (tool_name, description, parameters_json, http_method,"
                    + " url_template, headers_json, timeout_ms, enabled, updated_at)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String DELETE_TOOL = "DELETE FROM agentscope_custom_tool WHERE tool_name = ?";

    private static final String SELECT_SKILLS =
            "SELECT skill_name, description, content, enabled, updated_at"
                    + " FROM agentscope_custom_skill ORDER BY skill_name";

    private static final String SELECT_ENABLED_SKILLS = SELECT_SKILLS.replace(
            " ORDER BY skill_name", " WHERE enabled = 1 ORDER BY skill_name");

    private static final String SELECT_SKILL = SELECT_SKILLS.replace(
            " ORDER BY skill_name", " WHERE skill_name = ?");

    private static final String UPDATE_SKILL =
            "UPDATE agentscope_custom_skill SET description = ?, content = ?, enabled = ?, updated_at = ?"
                    + " WHERE skill_name = ?";

    private static final String INSERT_SKILL =
            "INSERT INTO agentscope_custom_skill (skill_name, description, content, enabled, updated_at)"
                    + " VALUES (?, ?, ?, ?, ?)";

    private static final String DELETE_SKILL = "DELETE FROM agentscope_custom_skill WHERE skill_name = ?";

    private static final String PROBE_TOOL = "SELECT tool_name FROM agentscope_custom_tool WHERE 1 = 0";

    private static final String PROBE_SKILL = "SELECT skill_name FROM agentscope_custom_skill WHERE 1 = 0";

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    /**
     * 创建存储并校验表结构。
     *
     * @param jdbcTemplate JDBC 模板
     * @param objectMapper JSON 序列化器
     */
    public JdbcCustomRegistryStore(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        verifyTable(PROBE_TOOL, "agentscope_custom_tool");
        verifyTable(PROBE_SKILL, "agentscope_custom_skill");
    }

    @Override
    public List<CustomToolDefinition> findAllTools() {
        return jdbcTemplate.query(SELECT_TOOLS, (rs, rowNum) -> mapTool(rs));
    }

    @Override
    public List<CustomToolDefinition> findEnabledTools() {
        return jdbcTemplate.query(SELECT_ENABLED_TOOLS, (rs, rowNum) -> mapTool(rs));
    }

    @Override
    public Optional<CustomToolDefinition> findTool(String name) {
        List<CustomToolDefinition> rows = jdbcTemplate.query(SELECT_TOOL, (rs, rowNum) -> mapTool(rs), name);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public void saveTool(CustomToolDefinition tool) {
        String parametersJson = writeJson(tool.parameters(), "parameters_json", tool.name());
        String headersJson = tool.headers() == null || tool.headers().isEmpty()
                ? null
                : writeJson(tool.headers(), "headers_json", tool.name());
        long now = System.currentTimeMillis();
        // 先更新再插入，兼容 SQLite / MySQL（避免依赖方言相关的 UPSERT 语法）。
        int updated = jdbcTemplate.update(
                UPDATE_TOOL,
                tool.description(),
                parametersJson,
                tool.httpMethod(),
                tool.urlTemplate(),
                headersJson,
                tool.timeoutMs(),
                tool.enabled() ? 1 : 0,
                now,
                tool.name());
        if (updated == 0) {
            jdbcTemplate.update(
                    INSERT_TOOL,
                    tool.name(),
                    tool.description(),
                    parametersJson,
                    tool.httpMethod(),
                    tool.urlTemplate(),
                    headersJson,
                    tool.timeoutMs(),
                    tool.enabled() ? 1 : 0,
                    now);
        }
    }

    @Override
    public boolean deleteTool(String name) {
        return jdbcTemplate.update(DELETE_TOOL, name) > 0;
    }

    @Override
    public List<CustomSkillDefinition> findAllSkills() {
        return jdbcTemplate.query(SELECT_SKILLS, (rs, rowNum) -> mapSkill(rs));
    }

    @Override
    public List<CustomSkillDefinition> findEnabledSkills() {
        return jdbcTemplate.query(SELECT_ENABLED_SKILLS, (rs, rowNum) -> mapSkill(rs));
    }

    @Override
    public Optional<CustomSkillDefinition> findSkill(String name) {
        List<CustomSkillDefinition> rows = jdbcTemplate.query(SELECT_SKILL, (rs, rowNum) -> mapSkill(rs), name);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public void saveSkill(CustomSkillDefinition skill) {
        long now = System.currentTimeMillis();
        int updated = jdbcTemplate.update(
                UPDATE_SKILL,
                skill.description(),
                skill.content(),
                skill.enabled() ? 1 : 0,
                now,
                skill.name());
        if (updated == 0) {
            jdbcTemplate.update(
                    INSERT_SKILL,
                    skill.name(),
                    skill.description(),
                    skill.content(),
                    skill.enabled() ? 1 : 0,
                    now);
        }
    }

    @Override
    public boolean deleteSkill(String name) {
        return jdbcTemplate.update(DELETE_SKILL, name) > 0;
    }

    /** 结果集映射为工具定义；JSON 字段解析失败时降级为空集合。 */
    private CustomToolDefinition mapTool(java.sql.ResultSet rs) throws java.sql.SQLException {
        String name = rs.getString("tool_name");
        return new CustomToolDefinition(
                name,
                rs.getString("description"),
                readMap(rs.getString("parameters_json"), "parameters_json", name),
                rs.getString("http_method"),
                rs.getString("url_template"),
                readStringMap(rs.getString("headers_json"), "headers_json", name),
                rs.getInt("timeout_ms"),
                rs.getInt("enabled") != 0,
                rs.getLong("updated_at"));
    }

    /** 结果集映射为技能定义。 */
    private CustomSkillDefinition mapSkill(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new CustomSkillDefinition(
                rs.getString("skill_name"),
                rs.getString("description"),
                rs.getString("content"),
                rs.getInt("enabled") != 0,
                rs.getLong("updated_at"));
    }

    private Map<String, Object> readMap(String json, String column, String name) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<LinkedHashMap<String, Object>>() {});
        } catch (Exception e) {
            log.warn("[admin] 自定义工具 JSON 字段解析失败，已按空处理：tool={}，column={}", name, column);
            return Map.of();
        }
    }

    private Map<String, String> readStringMap(String json, String column, String name) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<LinkedHashMap<String, String>>() {});
        } catch (Exception e) {
            log.warn("[admin] 自定义工具 JSON 字段解析失败，已按空处理：tool={}，column={}", name, column);
            return Map.of();
        }
    }

    private String writeJson(Object value, String column, String name) {
        try {
            return objectMapper.writeValueAsString(value == null ? Map.of() : value);
        } catch (Exception e) {
            throw new IllegalStateException("序列化自定义工具字段失败: " + column + "，tool=" + name, e);
        }
    }

    /** 启动校验表存在，避免运行期才发现缺表。 */
    private void verifyTable(String probe, String table) {
        try {
            jdbcTemplate.query(probe, rs -> null);
        } catch (DataAccessException e) {
            throw new IllegalStateException("管理后台自定义资源表未初始化: " + table + "。" + SCHEMA_HINT, e);
        }
    }
}
