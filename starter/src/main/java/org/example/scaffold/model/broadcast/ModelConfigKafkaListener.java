package org.example.scaffold.model.broadcast;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.model.service.ModelConfigService;
import org.springframework.kafka.annotation.KafkaListener;

/**
 * 模型配置 Kafka 广播消费者。
 *
 * <p>每个应用节点使用独立消费组（带随机后缀），保证同一事件被所有节点各消费一次；
 * 消费后仅重读数据库并刷新本地模型，失败保留旧模型，不抛出异常避免无限重试风暴。
 */
@Slf4j
public class ModelConfigKafkaListener {

    private final ModelConfigService modelConfigService;
    private final ObjectMapper objectMapper;

    /**
     * 创建监听器。
     *
     * @param modelConfigService 模型配置服务
     * @param objectMapper JSON 反序列化器
     */
    public ModelConfigKafkaListener(
            ModelConfigService modelConfigService, ObjectMapper objectMapper) {
        this.modelConfigService = modelConfigService;
        this.objectMapper = objectMapper;
    }

    /**
     * 消费配置变更事件并刷新本节点模型。
     *
     * @param payload 事件 JSON
     */
    @KafkaListener(
            topics = "${demo.model.broadcast.topic:agentscope.model.config.events}",
            groupId = "${demo.model.broadcast.group-prefix:agentscope-model-config-sync}-${random.uuid}")
    public void onEvent(String payload) {
        try {
            ModelConfigEvent event = objectMapper.readValue(payload, ModelConfigEvent.class);
            log.info("[model][broadcast] 收到配置变更事件，刷新本节点模型：eventId={}，action={}，sourceNode={}",
                    event.eventId(), event.action(), event.sourceNode());
            modelConfigService.refreshLocal();
        } catch (Exception e) {
            log.warn("[model][broadcast] 事件处理失败，保留当前模型：error={}",
                    e.getClass().getSimpleName());
        }
    }
}
