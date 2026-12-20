package org.example.scaffold.chat.queue;

/**
 * run 任务命令队列接口：生产端入队，Worker 端启动消费循环。
 *
 * <p>DB 是 run 状态事实源，队列只负责投递 START 命令；重复命令由 Worker 的 DB CAS 幂等忽略，
 * 队列不可用时创建接口返回 {@code 503 RUNTIME_UNAVAILABLE}。
 */
public interface RunQueue {

    /**
     * 同步投递命令，等待 broker 确认（或内存队列入队）后返回。
     *
     * @param command 任务命令
     * @throws RunQueueUnavailableException 队列不可用或入队超时
     */
    void enqueue(RunCommand command);

    /**
     * 启动消费循环并绑定处理器；重复调用应幂等。
     *
     * @param handler 命令处理器
     */
    void start(RunCommandHandler handler);

    /**
     * 停止消费循环并释放底层资源；不负责等待进行中的任务结束。
     */
    void stop();

    /** 暂停拉取新命令（已拉取的命令仍会完成处理）；默认空实现，供队列实现按需覆盖。 */
    default void pause() {
    }

    /** 恢复拉取命令；默认空实现，供队列实现按需覆盖。 */
    default void resume() {
    }

    /** 消费循环是否正在运行。 */
    boolean isRunning();
}
