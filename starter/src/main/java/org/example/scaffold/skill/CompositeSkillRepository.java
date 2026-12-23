package org.example.scaffold.skill;

import io.agentscope.core.skill.AgentSkill;
import io.agentscope.core.skill.repository.AgentSkillRepository;
import io.agentscope.core.skill.repository.AgentSkillRepositoryInfo;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 多技能仓库合并器：按顺序合并多个仓库，后出现的同名技能覆盖先出现的版本。
 *
 * <p>写操作委托给第一个可写仓库，避免误写只读仓库；关闭由外部注册表统一管理。
 */
public class CompositeSkillRepository implements AgentSkillRepository {

    private final List<AgentSkillRepository> delegates;

    /**
     * 创建合并仓库。
     *
     * @param delegates 子仓库列表（按优先级从低到高）
     */
    public CompositeSkillRepository(List<AgentSkillRepository> delegates) {
        this.delegates = List.copyOf(delegates);
    }

    @Override
    public AgentSkill getSkill(String name) {
        for (int i = delegates.size() - 1; i >= 0; i--) {
            AgentSkill skill = delegates.get(i).getSkill(name);
            if (skill != null) {
                return skill;
            }
        }
        return null;
    }

    @Override
    public List<String> getAllSkillNames() {
        return getAllSkills().stream().map(AgentSkill::getName).toList();
    }

    @Override
    public List<AgentSkill> getAllSkills() {
        Map<String, AgentSkill> merged = new LinkedHashMap<>();
        for (AgentSkillRepository delegate : delegates) {
            for (AgentSkill skill : delegate.getAllSkills()) {
                if (skill != null && skill.getName() != null) {
                    merged.put(skill.getName(), skill);
                }
            }
        }
        return new ArrayList<>(merged.values());
    }

    @Override
    public boolean save(List<AgentSkill> skills, boolean overwrite) {
        AgentSkillRepository target = writableDelegate();
        return target != null && target.save(skills, overwrite);
    }

    @Override
    public boolean delete(String name) {
        AgentSkillRepository target = writableDelegate();
        return target != null && target.delete(name);
    }

    @Override
    public boolean skillExists(String name) {
        return delegates.stream().anyMatch(d -> d.skillExists(name));
    }

    @Override
    public AgentSkillRepositoryInfo getRepositoryInfo() {
        return delegates.isEmpty() ? null : delegates.get(0).getRepositoryInfo();
    }

    @Override
    public String getSource() {
        return delegates.stream()
                .map(AgentSkillRepository::getSource)
                .reduce((a, b) -> a + "+" + b)
                .orElse("composite");
    }

    @Override
    public void setWriteable(boolean writeable) {
        AgentSkillRepository target = writableDelegate();
        if (target != null) {
            target.setWriteable(writeable);
        }
    }

    @Override
    public boolean isWriteable() {
        return writableDelegate() != null;
    }

    private AgentSkillRepository writableDelegate() {
        for (AgentSkillRepository delegate : delegates) {
            if (delegate.isWriteable()) {
                return delegate;
            }
        }
        return null;
    }
}
