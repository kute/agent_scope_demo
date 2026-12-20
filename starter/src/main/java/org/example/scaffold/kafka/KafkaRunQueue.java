package org.example.scaffold.kafka;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.WakeupException;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.example.scaffold.chat.queue.RunCommand;
import org.example.scaffold.chat.queue.RunCommandHandler;
import org.example.scaffold.chat.queue.RunQueue;
import org.example.scaffold.chat.queue.RunQueueUnavailableException;
import org.example.scaffold.observability.RunMetrics;
import org.example.scaffold.properties.RunProperties;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

/**
 * Kafka 任务队列实现：生产端 key=sessionId 同步等待 broker 确认；消费端按配置并发消费并手动提交 offset。
 *
 * <p>可靠性约定：
 * <ul>
 *   <li>生产端依赖 {@code spring.kafka.producer.*} 的 {@code acks=all} 与幂等生产者；</li>
 *   <li>消费端 {@code enable.auto.commit=false}，命令处理返回后同步提交 offset；</li>
 *   <li>仅空载荷或无法反序列化的坏命令写入死信主题；处理器自身抛出的异常只记录日志并提交 offset，
 *       由数据库事实源与 Reaper 兜底重投（避免瞬态 DB 故障导致命令错误进入 DLT）；</li>
 *   <li>{@code max.poll.interval.ms} 覆盖单 run 最大时长，避免长任务被踢出消费组；</li>
 *   <li>消费线程与业务执行线程分离由 Worker 负责，队列本身不占用 Netty 事件循环；</li>
 *   <li>{@link #pause()} 暂停拉取新命令（已拉取命令继续处理），{@link #resume()} 恢复。</li>
 * </ul>
 */
@Slf4j
public class KafkaRunQueue implements RunQueue {

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;
    private final RunProperties properties;
    private final KafkaProperties kafkaProperties;
    private final RunMetrics metrics;
    private final List<KafkaConsumer<String, String>> consumers = new CopyOnWriteArrayList<>();
    private final List<Thread> consumerThreads = new CopyOnWriteArrayList<>();

    private final Object lifecycleLock = new Object();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile boolean paused;
    private volatile RunCommandHandler handler;

    /**
     * 创建 Kafka 队列（默认指标门面）。
     *
     * @param kafkaTemplate  Spring Kafka 模板（String 序列化）
     * @param objectMapper   JSON 序列化器
     * @param properties     run 配置
     * @param kafkaProperties Spring Kafka 标准配置
     */
    public KafkaRunQueue(
            KafkaTemplate<String, String> kafkaTemplate,
            ObjectMapper objectMapper,
            RunProperties properties,
            KafkaProperties kafkaProperties) {
        this(kafkaTemplate, objectMapper, properties, kafkaProperties, new RunMetrics());
    }

    /**
     * 创建 Kafka 队列（可注入指标门面）。
     *
     * @param kafkaTemplate  Spring Kafka 模板（String 序列化）
     * @param objectMapper   JSON 序列化器
     * @param properties     run 配置
     * @param kafkaProperties Spring Kafka 标准配置
     * @param metrics        运行指标门面，可为空
     */
    public KafkaRunQueue(
            KafkaTemplate<String, String> kafkaTemplate,
            ObjectMapper objectMapper,
            RunProperties properties,
            KafkaProperties kafkaProperties,
            RunMetrics metrics) {
        if (kafkaTemplate == null || objectMapper == null || properties == null || kafkaProperties == null) {
            throw new IllegalArgumentException("KafkaRunQueue 依赖不能为空");
        }
        this.kafkaTemplate = kafkaTemplate;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.kafkaProperties = kafkaProperties;
        this.metrics = metrics == null ? new RunMetrics() : metrics;
    }

    @Override
    public void enqueue(RunCommand command) {
        if (command == null) {
            throw new IllegalArgumentException("命令不能为空");
        }
        String payload;
        try {
            payload = objectMapper.writeValueAsString(command);
        } catch (Exception e) {
            throw new RunQueueUnavailableException("命令序列化失败", e);
        }
        try {
            SendResult<String, String> result = kafkaTemplate
                    .send(properties.getKafka().getCommandsTopic(), command.sessionId(), payload)
                    .get(properties.getKafka().getProduceTimeout().toMillis(), TimeUnit.MILLISECONDS);
            log.info("[kafka] 命令入队成功：runId={}，sessionId={}，partition={}，offset={}",
                    command.runId(),
                    command.sessionId(),
                    result.getRecordMetadata().partition(),
                    result.getRecordMetadata().offset());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RunQueueUnavailableException("命令入队被中断", e);
        } catch (Exception e) {
            throw new RunQueueUnavailableException("任务队列暂不可用", e);
        }
    }

    @Override
    public void start(RunCommandHandler handler) {
        if (handler == null) {
            throw new IllegalArgumentException("命令处理器不能为空");
        }
        synchronized (lifecycleLock) {
            if (running.get()) {
                return;
            }
            this.handler = handler;
            running.set(true);
            int concurrency = Math.max(1, properties.getKafka().getConsumerConcurrency());
            for (int i = 0; i < concurrency; i++) {
                Thread thread = new Thread(() -> consumeLoop(), "kafka-run-command-consumer-" + i);
                thread.setDaemon(true);
                consumerThreads.add(thread);
                thread.start();
            }
            log.info("[kafka] 命令消费循环已启动：topic={}，group={}，concurrency={}",
                    properties.getKafka().getCommandsTopic(),
                    properties.getKafka().getConsumerGroupId(),
                    concurrency);
        }
    }

    @Override
    public void stop() {
        synchronized (lifecycleLock) {
            if (!running.compareAndSet(true, false)) {
                return;
            }
        }
        for (KafkaConsumer<String, String> current : consumers) {
            try {
                current.wakeup();
            } catch (RuntimeException e) {
                log.debug("[kafka] 唤醒消费者失败：error={}", e.getClass().getSimpleName());
            }
        }
        long joinTimeoutMs = Math.max(1000L, properties.getShutdownGrace().toMillis());
        for (Thread thread : consumerThreads) {
            try {
                thread.join(joinTimeoutMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (thread.isAlive()) {
                thread.interrupt();
            }
        }
        consumerThreads.clear();
        consumers.clear();
        log.info("[kafka] 命令消费循环已停止");
    }

    @Override
    public void pause() {
        paused = true;
        log.info("[kafka] 命令消费已暂停拉取");
    }

    @Override
    public void resume() {
        paused = false;
        log.info("[kafka] 命令消费已恢复拉取");
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    /** 单个消费线程循环：轮询、同步处理、同步提交 offset。 */
    private void consumeLoop() {
        Map<String, Object> consumerProps = kafkaProperties.buildConsumerProperties();
        consumerProps.put(ConsumerConfig.GROUP_ID_CONFIG, properties.getKafka().getConsumerGroupId());
        consumerProps.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        consumerProps.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        consumerProps.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        consumerProps.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        consumerProps.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, properties.getKafka().getMaxPollRecords());
        // 长任务执行期间避免超过 max.poll.interval.ms 被踢出消费组。
        // 注意：Kafka 客户端要求该项为 32 位 Integer，直接传 Duration#toMillis() 的 Long 会触发类型校验异常。
        long maxPollIntervalMs = properties.getRunTimeout()
                .plus(properties.getShutdownGrace())
                .plusMinutes(1)
                .toMillis();
        consumerProps.put(
                ConsumerConfig.MAX_POLL_INTERVAL_MS_CONFIG,
                (int) Math.min(Integer.MAX_VALUE, Math.max(1000L, maxPollIntervalMs)));

        KafkaConsumer<String, String> current = new KafkaConsumer<>(consumerProps);
        consumers.add(current);
        try {
            current.subscribe(List.of(properties.getKafka().getCommandsTopic()));
            while (running.get()) {
                if (paused) {
                    sleepQuietly(50L);
                    continue;
                }
                ConsumerRecords<String, String> records;
                try {
                    records = current.poll(Duration.ofMillis(200));
                } catch (WakeupException e) {
                    break;
                } catch (RuntimeException e) {
                    log.error("[kafka] 命令拉取失败：error={}", e.getClass().getSimpleName());
                    sleepQuietly(200L);
                    continue;
                }
                for (ConsumerRecord<String, String> record : records) {
                    processRecord(record);
                    commit(current, record);
                }
                updateLag(current);
            }
        } finally {
            try {
                current.close(Duration.ofSeconds(5));
            } catch (RuntimeException e) {
                log.warn("[kafka] 关闭消费者失败：error={}", e.getClass().getSimpleName());
            }
            consumers.remove(current);
        }
    }

    /** 处理单条记录：仅坏载荷转 DLT，处理器异常记录日志（由 Reaper 兜底）。 */
    private void processRecord(ConsumerRecord<String, String> record) {
        String value = record.value();
        if (value == null || value.isBlank()) {
            log.warn("[kafka] 收到空命令载荷，转死信：partition={}，offset={}",
                    record.partition(), record.offset());
            sendToDlt(record);
            return;
        }
        RunCommand command;
        try {
            command = objectMapper.readValue(value, RunCommand.class);
            if (command.type() == null) {
                throw new IllegalArgumentException("命令类型为空");
            }
        } catch (Exception e) {
            log.warn("[kafka] 命令反序列化失败，转死信：partition={}，offset={}，error={}",
                    record.partition(), record.offset(), e.getClass().getSimpleName());
            sendToDlt(record);
            return;
        }
        try {
            handler.handle(command);
        } catch (RuntimeException e) {
            // 数据库是事实源：处理器异常不提交 DLT，命令已由 offset 消费，滞留 run 由 Reaper 重投。
            log.error("[kafka] 命令处理器异常（提交 offset，等待 Reaper 对账）：runId={}，error={}",
                    command.runId(), e.getClass().getSimpleName());
        }
    }

    private void sendToDlt(ConsumerRecord<String, String> record) {
        String payload = record.value() == null ? "" : record.value();
        try {
            kafkaTemplate.send(properties.getKafka().getDltTopic(), record.key(), payload)
                    .get(properties.getKafka().getProduceTimeout().toMillis(), TimeUnit.MILLISECONDS);
            metrics.kafkaDlt();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.error("[kafka] 死信发送被中断：partition={}，offset={}",
                    record.partition(), record.offset());
        } catch (Exception e) {
            log.error("[kafka] 死信发送失败：partition={}，offset={}，error={}",
                    record.partition(), record.offset(), e.getClass().getSimpleName());
        }
    }

    private void commit(KafkaConsumer<String, String> current, ConsumerRecord<String, String> record) {
        try {
            current.commitSync(Map.of(
                    new TopicPartition(record.topic(), record.partition()),
                    new OffsetAndMetadata(record.offset() + 1)));
        } catch (RuntimeException e) {
            log.warn("[kafka] offset 提交失败：partition={}，offset={}，error={}",
                    record.partition(), record.offset(), e.getClass().getSimpleName());
        }
    }

    /** 汇总当前消费者已分配分区的滞后条数并更新指标。 */
    private void updateLag(KafkaConsumer<String, String> current) {
        try {
            var assignment = new ArrayList<>(current.assignment());
            if (assignment.isEmpty()) {
                return;
            }
            Map<TopicPartition, Long> endOffsets =
                    current.endOffsets(assignment, Duration.ofSeconds(2));
            long lag = 0L;
            for (TopicPartition partition : assignment) {
                Long end = endOffsets.get(partition);
                if (end == null) {
                    continue;
                }
                lag += Math.max(0L, end - current.position(partition));
            }
            metrics.updateConsumerLag(lag);
        } catch (RuntimeException e) {
            log.debug("[kafka] 更新消费滞后指标失败：error={}", e.getClass().getSimpleName());
        }
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
