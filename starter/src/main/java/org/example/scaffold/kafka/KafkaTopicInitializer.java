package org.example.scaffold.kafka;

import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.properties.RunProperties;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaAdmin;

/**
 * Kafka Topic 初始化器：仅在 {@code demo.run.kafka.auto-create-topics=true} 时创建主题。
 *
 * <p>生产环境应关闭自动创建，由运维按副本数/保留策略预先建 Topic；
 * broker 不可达时只记录警告，不阻塞应用启动（由创建接口的入队失败返回 503）。
 */
@Slf4j
public class KafkaTopicInitializer implements ApplicationRunner {

    private final KafkaAdmin kafkaAdmin;
    private final RunProperties properties;

    /**
     * 创建初始化器。
     *
     * @param kafkaAdmin Kafka 管理客户端
     * @param properties run 配置
     */
    public KafkaTopicInitializer(KafkaAdmin kafkaAdmin, RunProperties properties) {
        this.kafkaAdmin = kafkaAdmin;
        this.properties = properties;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!properties.getKafka().isAutoCreateTopics()) {
            log.info("[kafka] 已关闭 Topic 自动创建，跳过初始化");
            return;
        }
        try {
            kafkaAdmin.initialize();
            log.info("[kafka] Topic 初始化完成：commands={}，events={}，dlt={}",
                    properties.getKafka().getCommandsTopic(),
                    properties.getKafka().getEventsTopic(),
                    properties.getKafka().getDltTopic());
        } catch (RuntimeException e) {
            // 本地未启动 Kafka 时允许应用继续启动；创建 run 时再返回 503。
            log.warn("[kafka] Topic 初始化失败（Kafka 可能未启动）：{}", e.getClass().getSimpleName());
        }
    }
}
