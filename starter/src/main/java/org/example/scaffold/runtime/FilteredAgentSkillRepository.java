package org.example.scaffold.runtime;

import io.agentscope.core.skill.AgentSkill;
import io.agentscope.core.skill.repository.AgentSkillRepository;
import io.agentscope.core.skill.repository.AgentSkillRepositoryInfo;
import java.util.List;
import java.util.Set;

/**
 * 技能仓库过滤器：按名称屏蔽被管理后台取消挂载的技能。
 *
 * <p>只做「少即是多」的屏蔽，不改变仓库的写入语义；被屏蔽的技能对 Agent 完全不可见。
 */
public class FilteredAgentSkillRepository implements AgentSkillRepository {

    private final AgentSkillRepository delegate;
    private final Set<String> disabled;

    /**
     * 创建过滤仓库。
     *
     * @param delegate 实际技能仓库
     * @param disabled 被屏蔽的技能名称
     */
    public FilteredAgentSkillRepository(AgentSkillRepository delegate, Set<String> disabled) {
        this.delegate = delegate;
        this.disabled = disabled == null ? Set.of() : Set.copyOf(disabled);
    }

    @Override
    public AgentSkill getSkill(String name) {
        return disabled.contains(name) ? null : delegate.getSkill(name);
    }

    @Override
    public List<String> getAllSkillNames() {
        return delegate.getAllSkillNames().stream().filter(name -> !disabled.contains(name)).toList();
    }

    @Override
    public List<AgentSkill> getAllSkills() {
        return delegate.getAllSkills().stream()
                .filter(skill -> !disabled.contains(skill.getName()))
                .toList();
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
        return !disabled.contains(name) && delegate.skillExists(name);
    }

    @Override
    public AgentSkillRepositoryInfo getRepositoryInfo() {
        return delegate.getRepositoryInfo();
    }

    @Override
    public String getSource() {
        return delegate.getSource();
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
