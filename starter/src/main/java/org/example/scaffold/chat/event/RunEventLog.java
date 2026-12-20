package org.example.scaffold.chat.event;

import reactor.core.publisher.Flux;

/**
 * run 事件日志接口：按 runId 分区追加事件，支持按 offset 重放与 tail。
 *
 * <p>Kafka 实现使用 {@code agent.runs.events} 主题（key=runId）；内存实现仅用于测试/本地。
 * 事件正文包含用户内容与模型输出，接口实现禁止在日志中打印事件载荷。
 */
public interface RunEventLog {

    /**
     * 追加一条事件并返回其在分区内的坐标。
     *
     * @param event 事件载荷
     * @return 事件坐标
     * @throws RunEventLogUnavailableException 事件日志不可用
     */
    EventCoordinate append(RunEvent event);

    /**
     * 计算 run 所属分区（与事件追加使用同一分区规则）。
     *
     * @param runId 运行标识
     * @return 分区号
     */
    int partitionFor(String runId);

    /**
     * 查询指定分区当前水位。
     *
     * @param partition 分区号
     * @return 水位信息
     * @throws RunEventLogUnavailableException 事件日志不可用
     */
    EventLogBounds bounds(int partition);

    /**
     * 从指定 offset 开始持续读取指定 run 的事件（包含起始 offset），直到订阅被取消。
     *
     * <p>返回冷流：每次订阅创建独立读取资源；取消订阅必须及时关闭底层 consumer，
     * 不影响 run 状态。
     *
     * @param runId       运行标识（过滤同一分区内的其他 run 事件）
     * @param partition   分区号
     * @param startOffset 起始 offset（包含）
     * @return 事件记录流
     */
    Flux<RunEventRecord> readFrom(String runId, int partition, long startOffset);

    /** 事件日志分区总数。 */
    int partitions();
}
