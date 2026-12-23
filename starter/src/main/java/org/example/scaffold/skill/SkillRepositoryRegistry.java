package org.example.scaffold.skill;

import io.agentscope.core.skill.repository.AgentSkillRepository;
import java.util.List;

/**
 * 技能市场仓库注册表：在启动时创建并持有 Git / MySQL / PostgreSQL 技能仓库，
 * 供每个 Agent 共享读取，并在应用关闭时统一释放。
 */
public class SkillRepositoryRegistry implements AutoCloseable {

    private final List<AgentSkillRepository> repositories;
    private volatile boolean closed;

    /**
     * 创建注册表。
     *
     * @param repositories 技能仓库列表
     */
    public SkillRepositoryRegistry(List<AgentSkillRepository> repositories) {
        this.repositories = List.copyOf(repositories);
    }

    /** 返回全部仓库（只读列表）。 */
    public List<AgentSkillRepository> repositories() {
        return repositories;
    }

    /** 返回仓库数量。 */
    public int size() {
        return repositories.size();
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        for (AgentSkillRepository repository : repositories) {
            try {
                repository.close();
            } catch (Exception ignored) {
                // 单个仓库关闭失败不影响其余仓库释放。
            }
        }
    }
}
