package org.example.scaffold.kafka;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.example.scaffold.chat.event.EventCoordinate;
import org.example.scaffold.chat.event.EventLogBounds;
import org.example.scaffold.chat.event.RunEvent;
import org.example.scaffold.chat.event.RunEventLog;
import org.example.scaffold.chat.event.RunEventLogUnavailableException;
import org.example.scaffold.chat.event.RunEventRecord;
import org.example.scaffold.properties.RunProperties;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import reactor.core.publisher.Flux;
import reactor.kafka.receiver.KafkaReceiver;
import reactor.kafka.receiver.ReceiverOptions;

/**
 * Kafka 事件日志实现：事件 key=runId，按 runId 分区；SSE 通过 {@code partition:offset} 游标重放与 tail。
 *
 * <p>读取使用 reactor-kafka 手动分配单分区并 seek 到指定 offset，订阅取消时关闭 consumer；
 * 事件载荷包含用户正文，禁止在日志中输出事件内容。
 */
@Slf4j
public class KafkaRunEventLog implements RunEventLog {

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;
    private final RunProperties properties;
    private final KafkaProperties kafkaProperties;

    /**
     * 创建 Kafka 事件日志。
     *
     * @param kafkaTemplate   Spring Kafka 模板（String 序列化）
     * @param objectMapper    JSON 序列化器
     * @param properties      run 配置
     * @param kafkaProperties Spring Kafka 标准配置
     */
    public KafkaRunEventLog(
            KafkaTemplate<String, String> kafkaTemplate,
            ObjectMapper objectMapper,
            RunProperties properties,
            KafkaProperties kafkaProperties) {
        this.kafkaTemplate = kafkaTemplate;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.kafkaProperties = kafkaProperties;
    }

    @Override
    public EventCoordinate append(RunEvent event) {
        if (event == null) {
            throw new IllegalArgumentException("事件不能为空");
        }
        String payload;
        try {
            payload = objectMapper.writeValueAsString(event);
        } catch (Exception e) {
            throw new RunEventLogUnavailableException("事件序列化失败", e);
        }
        try {
            SendResult<String, String> result = kafkaTemplate
                    .send(properties.getKafka().getEventsTopic(), event.runId(), payload)
                    .get(properties.getKafka().getProduceTimeout().toMillis(), TimeUnit.MILLISECONDS);
            return new EventCoordinate(
                    result.getRecordMetadata().partition(), result.getRecordMetadata().offset());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RunEventLogUnavailableException("事件写入被中断", e);
        } catch (Exception e) {
            throw new RunEventLogUnavailableException("事件日志暂不可用", e);
        }
    }

    @Override
    public int partitionFor(String runId) {
        if (runId == null || runId.isBlank()) {
            throw new IllegalArgumentException("runId 不能为空");
        }
        return org.example.scaffold.kafka.EventPartitioner.partitionFor(
                runId, properties.getKafka().getTopicPartitions());
    }

    @Override
    public int partitions() {
        return properties.getKafka().getTopicPartitions();
    }

    @Override
    public EventLogBounds bounds(int partition) {
        Map<String, Object> props = kafkaProperties.buildConsumerProperties();
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "agent-sse-bounds-" + UUID.randomUUID());
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        TopicPartition topicPartition =
                new TopicPartition(properties.getKafka().getEventsTopic(), partition);
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(props)) {
            consumer.assign(List.of(topicPartition));
            long beginning = consumer.beginningOffsets(Set.of(topicPartition)).getOrDefault(topicPartition, 0L);
            long end = consumer.endOffsets(Set.of(topicPartition)).getOrDefault(topicPartition, 0L);
            return new EventLogBounds(beginning, end - 1L);
        } catch (RuntimeException e) {
            throw new RunEventLogUnavailableException("事件日志水位查询失败", e);
        }
    }

    @Override
    public Flux<RunEventRecord> readFrom(String runId, int partition, long startOffset) {
        if (startOffset < 0) {
            return Flux.error(new IllegalArgumentException("startOffset 不能为负数"));
        }
        Map<String, Object> props = kafkaProperties.buildConsumerProperties();
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "agent-sse-" + UUID.randomUUID());
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, 100);

        TopicPartition topicPartition =
                new TopicPartition(properties.getKafka().getEventsTopic(), partition);
        ReceiverOptions<String, String> options = ReceiverOptions.<String, String>create(props)
                .withKeyDeserializer(new StringDeserializer())
                .withValueDeserializer(new StringDeserializer())
                .assignment(List.of(topicPartition))
                .addAssignListener(partitions -> partitions.forEach(part -> part.seek(startOffset)));
        KafkaReceiver<String, String> receiver = KafkaReceiver.create(options);

        return receiver.receive()
                .<RunEventRecord>handle((record, sink) -> {
                    String value = record.value();
                    if (value == null || value.isBlank()) {
                        return;
                    }
                    try {
                        RunEvent event = objectMapper.readValue(value, RunEvent.class);
                        if (event.runId().equals(runId)) {
                            sink.next(new RunEventRecord(
                                    new EventCoordinate(record.partition(), record.offset()), event));
                            if (event.isTerminal()) {
                                sink.complete();
                            }
                        }
                    } catch (Exception e) {
                        log.warn("[kafka] 事件反序列化失败：partition={}，offset={}，error={}",
                                record.partition(), record.offset(), e.getClass().getSimpleName());
                    }
                })
                .doOnCancel(() -> log.debug("[kafka] 事件订阅已取消：runId={}，partition={}",
                        runId, partition));
    }
}
