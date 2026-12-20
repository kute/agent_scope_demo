package org.example.scaffold.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.example.scaffold.chat.event.EventCoordinate;
import org.example.scaffold.chat.event.EventLogBounds;
import org.example.scaffold.chat.event.RunEvent;
import org.example.scaffold.chat.event.RunEventRecord;
import org.example.scaffold.chat.event.RunEventType;
import org.example.scaffold.properties.RunProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;

/**
 * Kafka 真实集群集成测试（默认跳过）：验证事件日志追加、坐标分区一致、按 offset 重放/续流、
 * 模拟 API 实例重启后的游标续传，以及取消订阅不影响事件写入。
 *
 * <p>启用方式：先执行 {@code docker compose up -d --wait} 启动本地 Kafka，然后执行
 * {@code KAFKA_IT_ENABLED=true KAFKA_BOOTSTRAP_SERVERS=localhost:9092 mvn -pl starter test -Dtest=RunSseKafkaIT}。
 * 测试使用唯一 Topic 名并在结束时删除，避免污染本地 Topic。
 */
@EnabledIfEnvironmentVariable(named = "KAFKA_IT_ENABLED", matches = "true")
class RunSseKafkaIT {

    private static final Duration WAIT = Duration.ofSeconds(30);

    @Test
    void kafkaEventLogShouldReplayResumeAndKeepRunEventsAfterSubscriptionCancel() throws Exception {
        String bootstrap = System.getenv().getOrDefault(
                "KAFKA_BOOTSTRAP_SERVERS", "localhost:9092");
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String eventsTopic = "agent.runs.events.it-" + suffix;
        String commandsTopic = "agent.runs.commands.it-" + suffix;
        String dltTopic = "agent.runs.commands.dlt.it-" + suffix;

        RunProperties properties = new RunProperties();
        properties.getKafka().setEventsTopic(eventsTopic);
        properties.getKafka().setCommandsTopic(commandsTopic);
        properties.getKafka().setDltTopic(dltTopic);
        properties.getKafka().setTopicPartitions(3);
        properties.getKafka().setTopicReplicas(1);
        KafkaProperties kafkaProperties = new KafkaProperties();
        kafkaProperties.setBootstrapServers(List.of(bootstrap));

        Properties adminProps = new Properties();
        adminProps.put("bootstrap.servers", bootstrap);
        Map<String, Object> producerProps = Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap,
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.ACKS_CONFIG, "all",
                ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
        DefaultKafkaProducerFactory<String, String> producerFactory =
                new DefaultKafkaProducerFactory<>(producerProps);
        try (AdminClient admin = AdminClient.create(adminProps)) {
            admin.createTopics(List.of(
                            new NewTopic(eventsTopic, 3, (short) 1),
                            new NewTopic(commandsTopic, 3, (short) 1),
                            new NewTopic(dltTopic, 3, (short) 1)))
                    .all()
                    .get(WAIT.toSeconds(), TimeUnit.SECONDS);

            KafkaTemplate<String, String> template = new KafkaTemplate<>(producerFactory);
            ObjectMapper objectMapper = new ObjectMapper();
            KafkaRunEventLog eventLog =
                    new KafkaRunEventLog(template, objectMapper, properties, kafkaProperties);

            String runId = "it-run-" + suffix;
            int partition = eventLog.partitionFor(runId);
            EventCoordinate started =
                    eventLog.append(RunEvent.started(runId, "it-session", "it-trace"));
            EventCoordinate content = eventLog.append(RunEvent.content(runId, "first"));
            EventCoordinate completed = eventLog.append(RunEvent.completed(
                    runId, "COMPLETED", "{\"tokens\":1}", "it-msg-out"));

            assertThat(started.partition()).isEqualTo(partition);
            assertThat(content.partition()).isEqualTo(partition);
            assertThat(completed.partition()).isEqualTo(partition);
            assertThat(started.offset()).isLessThan(content.offset());
            assertThat(content.offset()).isLessThan(completed.offset());

            EventLogBounds bounds = eventLog.bounds(partition);
            assertThat(bounds.earliestOffset()).isLessThanOrEqualTo(started.offset());
            assertThat(bounds.latestOffset()).isGreaterThanOrEqualTo(completed.offset());

            // 模拟 API 实例重启：使用全新的 KafkaRunEventLog 与独立消费者组按游标续传
            KafkaRunEventLog restartedLog =
                    new KafkaRunEventLog(template, objectMapper, properties, kafkaProperties);
            List<RunEventRecord> resumed = restartedLog
                    .readFrom(runId, partition, started.offset() + 1L)
                    .take(2)
                    .collectList()
                    .block(WAIT);
            assertThat(resumed).isNotNull().hasSize(2);
            assertThat(resumed.get(0).coordinate().offset()).isEqualTo(content.offset());
            assertThat(resumed.get(0).event().type()).isEqualTo(RunEventType.CONTENT);
            assertThat(resumed.get(0).event().delta()).isEqualTo("first");
            assertThat(resumed.get(1).coordinate().offset()).isEqualTo(completed.offset());
            assertThat(resumed.get(1).event().type()).isEqualTo(RunEventType.RUN_COMPLETED);

            // 从头重放遇到终态事件应自然结束（不被 tail 阻塞）
            List<RunEventRecord> replay = restartedLog
                    .readFrom(runId, partition, started.offset())
                    .collectList()
                    .block(WAIT);
            assertThat(replay).isNotNull();
            assertThat(replay).extracting(record -> record.event().type())
                    .containsExactly(
                            RunEventType.RUN_STARTED,
                            RunEventType.CONTENT,
                            RunEventType.RUN_COMPLETED);

            // 客户端断开只取消本订阅，不改变 run 事件写入：取消后可继续从游标续流
            String secondRunId = "it-run-second-" + suffix;
            int secondPartition = eventLog.partitionFor(secondRunId);
            EventCoordinate secondStarted =
                    eventLog.append(RunEvent.started(secondRunId, "it-session-2", "it-trace-2"));
            RunEventRecord first = restartedLog
                    .readFrom(secondRunId, secondPartition, secondStarted.offset())
                    .take(1)
                    .blockFirst(WAIT);
            assertThat(first).isNotNull();
            assertThat(first.event().type()).isEqualTo(RunEventType.RUN_STARTED);

            eventLog.append(RunEvent.content(secondRunId, "after-disconnect"));
            eventLog.append(RunEvent.completed(
                    secondRunId, "COMPLETED", null, "it-msg-out-2"));
            List<RunEventRecord> secondResumed = restartedLog
                    .readFrom(secondRunId, secondPartition, first.coordinate().offset() + 1L)
                    .take(2)
                    .collectList()
                    .block(WAIT);
            assertThat(secondResumed).isNotNull().hasSize(2);
            assertThat(secondResumed.get(0).event().type()).isEqualTo(RunEventType.CONTENT);
            assertThat(secondResumed.get(1).event().type())
                    .isEqualTo(RunEventType.RUN_COMPLETED);
            assertTrue(restartedLog.partitions() == 3);
        } finally {
            producerFactory.destroy();
            try (AdminClient cleanup = AdminClient.create(adminProps)) {
                cleanup.deleteTopics(List.of(eventsTopic, commandsTopic, dltTopic))
                        .all()
                        .get(WAIT.toSeconds(), TimeUnit.SECONDS);
            } catch (Exception ignored) {
                // 清理失败不影响主断言，仅可能残留带 it- 前缀的测试 Topic
            }
        }
    }
}
