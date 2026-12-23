package org.example.scaffold.properties;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 模型配置多节点广播配置，绑定 {@code demo.model.broadcast.*}。
 *
 * <p>配置变更事件经 Kafka 广播到所有应用节点，事件只携带变更标识与时间，不包含 API Key、
 * 密文或 Model 对象；每个节点收到事件后自行重读数据库并热刷新本节点模型。
 */
@Data
@Validated
@ConfigurationProperties(prefix = "demo.model.broadcast")
public class ModelBroadcastProperties {

    /** 是否启用 Kafka 广播；仅在 Kafq 队列模式且形同开启时生效。 */
    private boolean enabled = true;

    /** 模型配置变更事件 Topic。 */
    @NotBlank
    private String topic = "agentscope.model.config.events";

    /** 消费者组前缀；实际组名为「前缀-节点随机标识」，保证每个节点都能收到广播。 */
    @NotBlank
    private String groupPrefix = "agentscope-model-config-sync";

    /** 事件保留时间。 */
    private java.time.Duration retention = java.time.Duration.ofDays(7);

    /** 分区数。 */
    private int partitions = 1;

    /** 副本数。 */
    private int replicas = 1;
}
