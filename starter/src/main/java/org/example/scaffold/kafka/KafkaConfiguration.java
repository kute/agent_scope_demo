package org.example.scaffold.kafka;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import org.apache.kafka.clients.admin.NewTopic;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.common.config.TopicConfig;
import org.example.scaffold.observability.RunMetrics;
import org.example.scaffold.properties.RunProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;

/**
 * Kafka 基础设施装配：Topic 定义、KafkaAdmin、命令队列与事件日志实现。
 *
 * <p>仅在 {@code demo.run.queue=kafka} 或 {@code demo.run.event-log=kafka} 时生效；
 * 生产端参数（{@code acks=all}、幂等生产者）来自 {@code spring.kafka.producer.*}，
 * 本类不写死 broker 地址与认证信息。
 */
@Slf4j
@Configuration
@ConditionalOnExpression(
        "'${demo.run.queue:kafka}' == 'kafka' or '${demo.run.event-log:kafka}' == 'kafka'")
public class KafkaConfiguration {

    /** Kafka 管理客户端：broker 不可达时不阻塞应用启动。 */
    @Bean
    public KafkaAdmin kafkaAdmin(KafkaProperties kafkaProperties) {
        KafkaAdmin admin = new KafkaAdmin(kafkaProperties.buildAdminProperties());
        admin.setFatalIfBrokerNotAvailable(false);
        return admin;
    }

    /** 命令 Topic。 */
    @Bean
    @ConditionalOnProperty(
            prefix = "demo.run.kafka", name = "auto-create-topics",
            havingValue = "true", matchIfMissing = true)
    public NewTopic runCommandsTopic(RunProperties properties) {
        return buildTopic(
                properties.getKafka().getCommandsTopic(),
                properties.getKafka().getTopicPartitions(),
                properties.getKafka().getTopicReplicas(),
                properties.getKafka().getCommandsRetention(),
                properties.getKafka().isTopicCleanupPolicyCompactDelete());
    }

    /** 事件 Topic。 */
    @Bean
    @ConditionalOnProperty(
            prefix = "demo.run.kafka", name = "auto-create-topics",
            havingValue = "true", matchIfMissing = true)
    public NewTopic runEventsTopic(RunProperties properties) {
        return buildTopic(
                properties.getKafka().getEventsTopic(),
                properties.getKafka().getTopicPartitions(),
                properties.getKafka().getTopicReplicas(),
                properties.getKafka().getEventsRetention(),
                properties.getKafka().isTopicCleanupPolicyCompactDelete());
    }

    /** 死信 Topic。 */
    @Bean
    @ConditionalOnProperty(
            prefix = "demo.run.kafka", name = "auto-create-topics",
            havingValue = "true", matchIfMissing = true)
    public NewTopic runCommandsDltTopic(RunProperties properties) {
        return buildTopic(
                properties.getKafka().getDltTopic(),
                properties.getKafka().getTopicPartitions(),
                properties.getKafka().getTopicReplicas(),
                properties.getKafka().getDltRetention(),
                properties.getKafka().isTopicCleanupPolicyCompactDelete());
    }

    /** Topic 初始化器（关闭自动创建时不注册）。 */
    @Bean
    @ConditionalOnProperty(
            prefix = "demo.run.kafka", name = "auto-create-topics",
            havingValue = "true", matchIfMissing = true)
    public KafkaTopicInitializer kafkaTopicInitializer(
            KafkaAdmin kafkaAdmin, RunProperties properties) {
        return new KafkaTopicInitializer(kafkaAdmin, properties);
    }

    /** Kafka 命令队列实现。 */
    @Bean
    @ConditionalOnProperty(
            prefix = "demo.run", name = "queue", havingValue = "kafka", matchIfMissing = true)
    public KafkaRunQueue kafkaRunQueue(
            KafkaTemplate<String, String> kafkaTemplate,
            ObjectMapper objectMapper,
            RunProperties properties,
            KafkaProperties kafkaProperties,
            RunMetrics runMetrics) {
        log.info("[kafka] 启用 Kafka 命令队列：topic={}", properties.getKafka().getCommandsTopic());
        return new KafkaRunQueue(
                kafkaTemplate, objectMapper, properties, kafkaProperties, runMetrics);
    }

    /** Kafka 事件日志实现。 */
    @Bean
    @ConditionalOnProperty(
            prefix = "demo.run", name = "event-log", havingValue = "kafka", matchIfMissing = true)
    public KafkaRunEventLog kafkaRunEventLog(
            KafkaTemplate<String, String> kafkaTemplate,
            ObjectMapper objectMapper,
            RunProperties properties,
            KafkaProperties kafkaProperties) {
        log.info("[kafka] 启用 Kafka 事件日志：topic={}", properties.getKafka().getEventsTopic());
        return new KafkaRunEventLog(kafkaTemplate, objectMapper, properties, kafkaProperties);
    }

    private static NewTopic buildTopic(
            String name, int partitions, int replicas, Duration retention, boolean compactDelete) {
        return TopicBuilder.name(name)
                .partitions(partitions)
                .replicas(replicas)
                .config(TopicConfig.RETENTION_MS_CONFIG, Long.toString(retention.toMillis()))
                .config(TopicConfig.CLEANUP_POLICY_CONFIG, compactDelete ? "compact,delete" : "delete")
                .build();
    }
}
