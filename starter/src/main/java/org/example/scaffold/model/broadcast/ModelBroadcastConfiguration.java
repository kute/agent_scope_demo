package org.example.scaffold.model.broadcast;

import org.example.scaffold.properties.ModelBroadcastProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 模型配置广播基础装配：默认提供空实现，Kafka 模式由 {@link ModelBroadcastKafkaConfiguration} 覆盖。
 */
@Configuration
@EnableConfigurationProperties(ModelBroadcastProperties.class)
public class ModelBroadcastConfiguration {

    /**
     * 空广播器：非 Kafka 队列模式或显式关闭广播时生效。
     *
     * @return NoopModelConfigBroadcaster
     */
    @Bean
    @ConditionalOnMissingBean(ModelConfigBroadcaster.class)
    @ConditionalOnExpression("'${demo.run.queue:kafka}' != 'kafka' or '${demo.model.broadcast.enabled:true}' == 'false'")
    public ModelConfigBroadcaster noopModelConfigBroadcaster() {
        return new NoopModelConfigBroadcaster();
    }
}
