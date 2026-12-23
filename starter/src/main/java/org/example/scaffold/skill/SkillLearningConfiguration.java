package org.example.scaffold.skill;

import org.example.scaffold.properties.SkillLearningProperties;
import org.example.scaffold.runtime.AgentFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 技能自学习装配：开启且配置后台整理时启动长生命周期整理维护组件。
 */
@Configuration
public class SkillLearningConfiguration {

    /**
     * 创建技能后台整理生命周期组件。
     *
     * @param agentFactory Agent 工厂
     * @param properties   技能学习配置
     * @return 生命周期组件
     */
    @Bean
    @ConditionalOnExpression(
            "'${demo.agent.skills.learning.enabled:false}' == 'true'"
                    + " and '${demo.agent.skills.learning.curator.enabled:false}' == 'true'")
    public SkillCuratorLifecycle skillCuratorLifecycle(
            AgentFactory agentFactory, SkillLearningProperties properties) {
        return new SkillCuratorLifecycle(agentFactory, properties);
    }
}
