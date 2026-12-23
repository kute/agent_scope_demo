package org.example.scaffold.model.broadcast;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.properties.ModelBroadcastProperties;
import org.springframework.kafka.core.KafkaTemplate;

/**
 * Kafka 模型配置广播器：把轻量事件写入专用 Topic。
 *
 * <p>发送失败只记录告警，不阻断本地配置切换；消费端幂等重读数据库，
 * 因此重复投递或短暂延迟不会导致配置不一致。
 */
@Slf4j
public class KafkaModelConfigBroadcaster implements ModelConfigBroadcaster {

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;
    private final ModelBroadcastProperties properties;

    /**
     * 创建 Kafka 广播器。
     *
     * @param kafkaTemplate Kafka 生产者模板
     * @param objectMapper JSON 序列化器
     * @param properties 广播配置
     */
    public KafkaModelConfigBroadcaster(
            KafkaTemplate<String, String> kafkaTemplate,
            ObjectMapper objectMapper,
            ModelBroadcastProperties properties) {
        this.kafkaTemplate = kafkaTemplate;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    @Override
    public void publish(ModelConfigEvent event) {
        try {
            String payload = objectMapper.writeValueAsString(event);
            kafkaTemplate.send(properties.getTopic(), event.eventId(), payload)
                    .whenComplete((result, error) -> {
                        if (error != null) {
                            log.warn("[model][broadcast] 事件发送失败：eventId={}，action={}，error={}",
                                    event.eventId(), event.action(), error.getClass().getSimpleName());
                        } else {
                            log.debug("[model][broadcast] 事件已发送：eventId={}，action={}，topic={}",
                                    event.eventId(), event.action(), properties.getTopic());
                        }
                    });
        } catch (Exception e) {
            log.warn("[model][broadcast] 事件序列化/发送异常：eventId={}，action={}，error={}",
                    event.eventId(), event.action(), e.getClass().getSimpleName());
        }
    }
}
