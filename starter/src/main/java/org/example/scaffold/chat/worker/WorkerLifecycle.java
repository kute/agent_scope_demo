package org.example.scaffold.chat.worker;

import java.time.Duration;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.chat.queue.RunQueue;
import org.example.scaffold.properties.RunProperties;
import org.springframework.context.SmartLifecycle;

/**
 * Worker 生命周期管理：随应用启动命令消费与 Reaper，并在停机时按优雅下线流程收敛。
 *
 * <p>下线顺序：
 * <ol>
 *   <li>暂停队列拉取新命令（已拉取命令继续处理），并通知 {@link RunWorker} 不再领取新任务；</li>
 *   <li>在 {@code demo.run.shutdown-grace} 内等待本地进行中的 run 正常完成；</li>
 *   <li>宽限期结束仍有未完成 run：停止 Reaper，取消本地执行流并把租约 CAS 释放回 {@code QUEUED}
 *       （不写终态、不写终态事件），由 Kafka rebalance 与下一轮 Reaper 重投；</li>
 *   <li>停止队列消费循环与 Worker 执行线程池。</li>
 * </ol>
 *
 * <p>说明：命令消费与 run 执行解耦（消费线程领取后提交独立执行线程池并继续提交 offset），
 * 因此中途崩溃/下线未完成的任务最终由数据库租约与 Reaper 兜底恢复。
 */
@Slf4j
public class WorkerLifecycle implements SmartLifecycle {

    private final RunQueue queue;
    private final RunWorker worker;
    private final RunReaper reaper;
    private final RunProperties properties;
    private volatile boolean running;

    /**
     * 创建 Worker 生命周期管理器。
     *
     * @param queue      任务命令队列
     * @param worker     run 执行 Worker
     * @param reaper     对账器
     * @param properties run 配置
     */
    public WorkerLifecycle(
            RunQueue queue, RunWorker worker, RunReaper reaper, RunProperties properties) {
        if (queue == null || worker == null || reaper == null || properties == null) {
            throw new IllegalArgumentException("WorkerLifecycle 依赖不能为空");
        }
        this.queue = queue;
        this.worker = worker;
        this.reaper = reaper;
        this.properties = properties;
    }

    /** 启动消费循环与 Reaper；重复调用幂等。 */
    @Override
    public synchronized void start() {
        if (running) {
            return;
        }
        worker.resumeAccepting();
        queue.start(worker);
        reaper.start();
        running = true;
        log.info("[worker] 生命周期启动完成：workerId={}，依赖队列={}",
                worker.workerId(), queue.getClass().getSimpleName());
    }

    /** 优雅下线：暂停拉取 → 等待宽限 → 释放未完成租约 → 停止队列与线程池。 */
    @Override
    public synchronized void stop() {
        if (!running) {
            return;
        }
        running = false;
        queue.pause();
        worker.beginShutdown();
        Duration grace = properties.getShutdownGrace();
        boolean idle = worker.awaitIdle(grace == null ? Duration.ZERO : grace);
        reaper.stop();
        if (!idle) {
            int remaining = worker.activeCount();
            worker.abortInFlightForShutdown();
            log.warn("[worker] 优雅下线宽限期已到，仍有 {} 个 run 未完成，已释放租约等待重投：workerId={}",
                    remaining, worker.workerId());
        }
        queue.stop();
        worker.close();
        log.info("[worker] 生命周期已停止：workerId={}，idleBeforeStop={}", worker.workerId(), idle);
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public boolean isAutoStartup() {
        return true;
    }

    @Override
    public int getPhase() {
        return 0;
    }
}
