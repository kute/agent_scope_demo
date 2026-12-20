package org.example.scaffold.chat.queue;

/**
 * 任务命令处理器：由 Worker 实现，负责单个命令的幂等消费与执行。
 *
 * <p>处理器应自行捕获业务异常并落库终态，不应向队列抛出可重试异常；
 * 返回后队列提交对应 offset。
 */
@FunctionalInterface
public interface RunCommandHandler {

    /**
     * 处理一条任务命令。
     *
     * @param command 任务命令
     */
    void handle(RunCommand command);
}
