package org.example.scaffold.skill;

import io.agentscope.harness.agent.HarnessAgent;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.properties.SkillLearningProperties;
import org.example.scaffold.runtime.AgentFactory;
import org.example.scaffold.runtime.contract.AgentCommand;
import org.springframework.context.SmartLifecycle;

/**
 * 技能后台整理生命周期：维护一个长生命周期维护 Agent，使 SkillCurator 定时任务持续运行。
 *
 * <p>普通对话 Agent 每次 run 创建并在结束时关闭，无法承载按周期触发的整理任务，
 * 因此这里单独保留一个维护 Agent，直到应用关闭才释放。
 */
@Slf4j
public class SkillCuratorLifecycle implements SmartLifecycle {

    private final AgentFactory agentFactory;
    private final SkillLearningProperties properties;
    private volatile HarnessAgent maintenanceAgent;
    private volatile boolean running;

    /**
     * 创建技能整理生命周期组件。
     *
     * @param agentFactory Agent 工厂
     * @param properties   技能学习配置
     */
    public SkillCuratorLifecycle(AgentFactory agentFactory, SkillLearningProperties properties) {
        this.agentFactory = agentFactory;
        this.properties = properties;
    }

    @Override
    public synchronized void start() {
        if (running) {
            return;
        }
        if (!properties.isEnabled()
                || properties.getCurator() == null
                || !properties.getCurator().isEnabled()) {
            running = true;
            return;
        }
        AgentCommand command = new AgentCommand(
                "skill-curator-maintenance",
                "skill-curator-maintenance",
                "system",
                "",
                null,
                java.util.List.of(),
                java.util.List.of());
        this.maintenanceAgent = agentFactory.createMaintenanceAgent(command);
        this.running = true;
        log.info("[skill] 技能后台整理维护 Agent 已启动：intervalHours={}",
                properties.getCurator().getIntervalHours());
    }

    @Override
    public synchronized void stop() {
        running = false;
        HarnessAgent agent = maintenanceAgent;
        maintenanceAgent = null;
        if (agent != null) {
            try {
                agent.close();
                log.info("[skill] 技能后台整理维护 Agent 已关闭");
            } catch (Exception e) {
                log.warn("[skill] 技能后台整理维护 Agent 关闭失败：{}", e.getClass().getSimpleName());
            }
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        return Integer.MIN_VALUE + 100;
    }
}
