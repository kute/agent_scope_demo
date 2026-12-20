package org.example.scaffold.admin;

import java.util.List;
import java.util.Optional;

/**
 * 管理后台自定义工具与技能存储契约。
 *
 * <p>两张表结构独立（工具含 HTTP 调用配置，技能含 Markdown 正文），但读写模式一致，
 * 因此合并为一个存储接口，避免为每种自定义资源各写一套 JDBC 样板。
 */
public interface CustomRegistryStore {

    /**
     * 列出全部自定义工具（按名称排序）。
     *
     * @return 工具定义列表
     */
    List<CustomToolDefinition> findAllTools();

    /**
     * 列出已启用的自定义工具。
     *
     * @return 工具定义列表
     */
    List<CustomToolDefinition> findEnabledTools();

    /**
     * 按名称查询自定义工具。
     *
     * @param name 工具名称
     * @return 工具定义，不存在时为空
     */
    Optional<CustomToolDefinition> findTool(String name);

    /**
     * 保存（存在则更新）自定义工具。
     *
     * @param tool 工具定义
     */
    void saveTool(CustomToolDefinition tool);

    /**
     * 删除自定义工具。
     *
     * @param name 工具名称
     * @return 是否删除成功
     */
    boolean deleteTool(String name);

    /**
     * 列出全部自定义技能（按名称排序）。
     *
     * @return 技能定义列表
     */
    List<CustomSkillDefinition> findAllSkills();

    /**
     * 列出已启用的自定义技能。
     *
     * @return 技能定义列表
     */
    List<CustomSkillDefinition> findEnabledSkills();

    /**
     * 按名称查询自定义技能。
     *
     * @param name 技能名称
     * @return 技能定义，不存在时为空
     */
    Optional<CustomSkillDefinition> findSkill(String name);

    /**
     * 保存（存在则更新）自定义技能。
     *
     * @param skill 技能定义
     */
    void saveSkill(CustomSkillDefinition skill);

    /**
     * 删除自定义技能。
     *
     * @param name 技能名称
     * @return 是否删除成功
     */
    boolean deleteSkill(String name);
}
