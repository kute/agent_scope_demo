package org.example.scaffold.chat.queue;

/**
 * 任务队列不可用异常：Kafka 生产超时、broker 不可达或内存队列已满。
 */
public class RunQueueUnavailableException extends RuntimeException {

    /**
     * 创建队列不可用异常。
     *
     * @param message 安全错误信息
     */
    public RunQueueUnavailableException(String message) {
        super(message);
    }

    /**
     * 创建队列不可用异常（保留底层原因，仅用于服务端日志）。
     *
     * @param message 安全错误信息
     * @param cause   底层异常
     */
    public RunQueueUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
