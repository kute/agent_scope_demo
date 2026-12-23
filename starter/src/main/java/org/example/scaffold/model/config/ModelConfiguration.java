package org.example.scaffold.model.config;

import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.common.crypto.SensitiveTextCipher;
import org.example.scaffold.model.broadcast.ModelConfigBroadcaster;
import org.example.scaffold.model.persistence.JdbcModelConfigStore;
import org.example.scaffold.model.persistence.ModelConfigStore;
import org.example.scaffold.model.provider.ModelProvider;
import org.example.scaffold.model.provider.ModelStrategy;
import org.example.scaffold.model.runtime.ReloadableModel;
import org.example.scaffold.model.service.ModelConfigService;
import org.example.scaffold.properties.ModelCryptoProperties;
import org.example.scaffold.properties.ModelProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * 模型基础设施装配：配置表读写、加解密、模型客户端工厂、可重载模型与配置服务。
 *
 * <p>启动时由 {@link ModelConfigService} 加载配置：表缺失、配置非法或密文无法解密均快速失败；
 * 无可用 Key 时 Bean 仍正常创建，但 {@link ReloadableModel} 保持未配置状态，由入口进入离线模式。
 */
@Configuration
@EnableConfigurationProperties({ModelProperties.class, ModelCryptoProperties.class})
@Slf4j
public class ModelConfiguration {

    @Bean
    public SensitiveTextCipher sensitiveTextCipher(ModelCryptoProperties properties) {
        log.info(
                "[model] 加解密配置加载完成：passwordConfigured={}，saltConfigured={}",
                properties.hasPassword(),
                properties.hasSalt());
        return new SensitiveTextCipher(properties.getPassword(), properties.getSalt());
    }

    @Bean
    public ModelConfigStore modelConfigStore(
            JdbcTemplate jdbcTemplate, PlatformTransactionManager transactionManager) {
        ModelConfigStore store = new JdbcModelConfigStore(jdbcTemplate, transactionManager);
        log.info("[model] 模型配置存储初始化完成");
        return store;
    }

    /** 聚合组件扫描发现的全部厂商策略，新增策略后自动加入注册表。 */
    @Bean
    public ModelProvider modelProvider(List<ModelStrategy> strategies) {
        return new ModelProvider(strategies);
    }

    /** 可原子替换底层模型的 Bean，供 HarnessAgent 长期持有。 */
    @Bean
    public ReloadableModel agentModel() {
        return new ReloadableModel();
    }

    /** 启动加载数据库配置并初始化模型；运行期可刷新或保存后热切换。 */
    @Bean
    public ModelConfigService modelConfigService(
            ModelProperties modelProperties,
            ModelConfigStore modelConfigStore,
            SensitiveTextCipher sensitiveTextCipher,
            ModelProvider modelProvider,
            ReloadableModel agentModel,
            ObjectProvider<ModelConfigBroadcaster> broadcasterProvider) {
        ModelConfigService service = new ModelConfigService(
                modelProperties,
                modelConfigStore,
                sensitiveTextCipher,
                modelProvider,
                agentModel);
        service.setBroadcaster(broadcasterProvider.getIfAvailable());
        return service;
    }
}
