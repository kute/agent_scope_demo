package org.example.scaffold.runtime;

import io.agentscope.core.skill.AgentSkill;
import io.agentscope.core.skill.repository.AgentSkillRepository;
import io.agentscope.core.skill.repository.AgentSkillRepositoryInfo;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 技能仓库合并器：把 classpath 内置技能与数据库自定义技能合并成一个仓库。
 *
 * <p>合并规则：
 * <ul>
 *   <li>同名技能以数据库版本覆盖内置版本（便于在不改代码的前提下改写技能内容）；</li>
 *   <li>内置技能保持原有顺序，数据库新增技能追加在后面；</li>
 *   <li>写入类操作（save / delete / writeable）一律委托给内置仓库，数据库技能只通过管理页维护，
 *       避免运行期悄悄改写数据库。</li>
 * </ul>
 */
public class DatabaseAwareSkillRepository implements AgentSkillRepository {

    private final AgentSkillRepository delegate;
    private final Map<String, AgentSkill> databaseSkills;

    /**
     * 创建合并仓库。
     *
     * @param delegate       内置技能仓库（classpath）
     * @param databaseSkills 数据库自定义技能
     */
    public DatabaseAwareSkillRepository(AgentSkillRepository delegate, List<AgentSkill> databaseSkills) {
        this.delegate = delegate;
        Map<String, AgentSkill> skills = new LinkedHashMap<>();
        for (AgentSkill skill : databaseSkills) {
            skills.put(skill.getName(), skill);
        }
        this.databaseSkills = Map.copyOf(skills);
    }

    @Override
    public AgentSkill getSkill(String name) {
        AgentSkill fromDatabase = databaseSkills.get(name);
        return fromDatabase != null ? fromDatabase : delegate.getSkill(name);
    }

    @Override
    public List<String> getAllSkillNames() {
        return getAllSkills().stream().map(AgentSkill::getName).toList();
    }

    @Override
    public List<AgentSkill> getAllSkills() {
        Map<String, AgentSkill> merged = new LinkedHashMap<>();
        for (AgentSkill skill : delegate.getAllSkills()) {
            merged.put(skill.getName(), skill);
        }
        // 数据库版本覆盖同名内置技能，并追加数据库新增技能。
        merged.putAll(databaseSkills);
        return new ArrayList<>(merged.values());
    }

    @Override
    public boolean save(List<AgentSkill> skills, boolean overwrite) {
        return delegate.save(skills, overwrite);
    }

    @Override
    public boolean delete(String name) {
        return delegate.delete(name);
    }

    @Override
    public boolean skillExists(String name) {
        return databaseSkills.containsKey(name) || delegate.skillExists(name);
    }

    @Override
    public AgentSkillRepositoryInfo getRepositoryInfo() {
        return delegate.getRepositoryInfo();
    }

    @Override
    public String getSource() {
        return delegate.getSource() + "+database";
    }

    @Override
    public void setWriteable(boolean writeable) {
        delegate.setWriteable(writeable);
    }

    @Override
    public boolean isWriteable() {
        return delegate.isWriteable();
    }

    @Override
    public void close() {
        delegate.close();
    }
}
