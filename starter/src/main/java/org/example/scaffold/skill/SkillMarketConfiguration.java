package org.example.scaffold.skill;

import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.properties.SkillMarketProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 技能市场装配：开启后加载 Git / MySQL / PostgreSQL 技能仓库，并在关闭时释放资源。
 */
@Configuration
@Slf4j
public class SkillMarketConfiguration {

    /**
     * 创建技能市场仓库注册表。
     *
     * @param properties 技能市场配置
     * @return 仓库注册表
     */
    @Bean
    @ConditionalOnProperty(prefix = "demo.agent.skills.market", name = "enabled",
            havingValue = "true")
    public SkillRepositoryRegistry skillRepositoryRegistry(SkillMarketProperties properties) {
        SkillRepositoryRegistry registry = SkillMarketRepositoryFactory.build(properties);
        log.info("[skill] 技能市场已启用：repositories={}", registry.size());
        return registry;
    }
}
