package org.example.scaffold.chat.event;

/**
 * 事件日志不可用异常：Kafka 生产失败、读取超时或 broker 不可达。
 */
public class RunEventLogUnavailableException extends RuntimeException {

    /**
     * 创建异常。
     *
     * @param message 安全错误信息
     */
    public RunEventLogUnavailableException(String message) {
        super(message);
    }

    /**
     * 创建异常（保留底层原因，仅用于服务端日志）。
     *
     * @param message 安全错误信息
     * @param cause   底层异常
     */
    public RunEventLogUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
