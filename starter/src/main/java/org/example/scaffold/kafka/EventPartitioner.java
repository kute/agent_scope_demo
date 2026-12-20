package org.example.scaffold.kafka;

import java.nio.charset.StandardCharsets;
import org.apache.kafka.common.utils.Utils;

/**
 * 事件分区计算：与 Kafka 默认分区器（murmur2）保持一致，保证 SSE 游标 partition 可校验。
 */
public final class EventPartitioner {

    private EventPartitioner() {
    }

    /**
     * 计算 run 所属分区。
     *
     * @param runId      运行标识
     * @param partitions 分区总数
     * @return 分区号
     */
    public static int partitionFor(String runId, int partitions) {
        if (runId == null || runId.isBlank()) {
            throw new IllegalArgumentException("runId 不能为空");
        }
        if (partitions < 1) {
            throw new IllegalArgumentException("分区数必须大于 0");
        }
        int hash = Utils.murmur2(runId.getBytes(StandardCharsets.UTF_8));
        return Utils.toPositive(hash) % partitions;
    }
}
