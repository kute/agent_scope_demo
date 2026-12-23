package org.example.scaffold.model.broadcast;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import org.example.scaffold.model.service.ModelConfigService;
import org.example.scaffold.properties.ModelBroadcastProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;

/**
 * Kafka 模型配置广播装配：仅在 Kafka 队列模式且广播开启时生效。
 *
 * <p>每个节点以独立消费组订阅同一 Topic，实现真正的广播语义；事件不含密钥。
 */
@Slf4j
@Configuration
@EnableKafka
@ConditionalOnExpression("'${demo.run.queue:kafka}' == 'kafka' and '${demo.model.broadcast.enabled:true}' != 'false'")
public class ModelBroadcastKafkaConfiguration {

    /**
     * 配置变更 Topic（仅在自动建 Topic 开启时注册）。
     *
     * @param properties 广播配置
     * @return NewTopic
     */
    @Bean
    @ConditionalOnProperty(
            prefix = "demo.run.kafka", name = "auto-create-topics",
            havingValue = "true", matchIfMissing = true)
    public NewTopic modelConfigEventsTopic(ModelBroadcastProperties properties) {
        Duration retention = properties.getRetention() == null
                ? Duration.ofDays(7)
                : properties.getRetention();
        return TopicBuilder.name(properties.getTopic())
                .partitions(properties.getPartitions())
                .replicas(properties.getReplicas())
                .config(TopicConfig.RETENTION_MS_CONFIG, Long.toString(retention.toMillis()))
                .build();
    }

    /**
     * Kafka 广播器。
     *
     * @param kafkaTemplate Kafka 模板
     * @param objectMapper JSON 序列化器
     * @param properties 广播配置
     * @return KafkaModelConfigBroadcaster
     */
    @Bean
    public ModelConfigBroadcaster kafkaModelConfigBroadcaster(
            KafkaTemplate<String, String> kafkaTemplate,
            ObjectMapper objectMapper,
            ModelBroadcastProperties properties) {
        log.info("[model][broadcast] 启用 Kafka 模型配置广播：topic={}，groupPrefix={}",
                properties.getTopic(), properties.getGroupPrefix());
        return new KafkaModelConfigBroadcaster(kafkaTemplate, objectMapper, properties);
    }

    /**
     * Kafka 监听器。
     *
     * @param modelConfigService 模型配置服务
     * @param objectMapper JSON 反序列化器
     * @return ModelConfigKafkaListener
     */
    @Bean
    public ModelConfigKafkaListener modelConfigKafkaListener(
            ModelConfigService modelConfigService, ObjectMapper objectMapper) {
        return new ModelConfigKafkaListener(modelConfigService, objectMapper);
    }
}
