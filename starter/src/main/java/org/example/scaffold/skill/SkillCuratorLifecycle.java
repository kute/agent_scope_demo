package org.example.scaffold.skill;

import io.agentscope.harness.agent.HarnessAgent;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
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
    private volatile ScheduledExecutorService scheduler;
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
        int intervalHours = Math.max(1, properties.getCurator().getIntervalHours());
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "skill-curator-maintenance");
            thread.setDaemon(true);
            return thread;
        });
        this.scheduler = executor;
        this.running = true;
        // SkillCuratorMiddleware 只在 Agent 调用完成时触发；维护 Agent 不会收到用户消息，
        // 因此必须由生命周期组件按周期主动调用 runCuratorOnce()，否则后台整理永远不会执行。
        executor.scheduleWithFixedDelay(
                this::runCuratorOnce, 0, intervalHours, TimeUnit.HOURS);
        log.info("[skill] 技能后台整理维护 Agent 已启动：intervalHours={}", intervalHours);
    }

    @Override
    public synchronized void stop() {
        running = false;
        ScheduledExecutorService executor = scheduler;
        scheduler = null;
        if (executor != null) {
            executor.shutdownNow();
        }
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

    /** 执行一次后台整理；由调度线程周期触发，失败只记录告警不影响后续调度。 */
    void runCuratorOnce() {
        HarnessAgent agent = maintenanceAgent;
        if (!running || agent == null) {
            return;
        }
        try {
            var report = agent.runCuratorOnce();
            if (report == null) {
                return;
            }
            report.subscribe(
                    value -> log.info("[skill] 技能后台整理完成：report={}", value),
                    error -> log.warn("[skill] 技能后台整理执行失败：error={}",
                            error.getClass().getSimpleName()));
        } catch (RuntimeException e) {
            log.warn("[skill] 技能后台整理触发失败：error={}", e.getClass().getSimpleName());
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
