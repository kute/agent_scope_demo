package org.example.demo.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.agentscope.harness.agent.HarnessAgent;
import org.example.demo.channel.ChannelDemo;
import org.example.demo.init.DemoAgentConfiguration;
import org.example.scaffold.model.service.ModelConfigService;
import org.example.scaffold.properties.AgentProperties;
import org.example.scaffold.runtime.AgentFactory;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * 演示运行器开关测试：{@code demo.runner.enabled} 默认关闭时不注册 {@link AgentDemoRunner}
 * 与演示用 {@link HarnessAgent} Bean；显式开启后才注册。
 */
class AgentDemoRunnerConditionTest {

    /** 仅导入被测配置类，依赖全部用 mock 顶替，避免触发真实模型、工作区与数据库。 */
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(ImportConfiguration.class)
            .withBean(AgentProperties.class, AgentProperties::new)
            .withBean(ModelConfigService.class, () -> mock(ModelConfigService.class))
            .withBean(ChannelDemo.class, () -> mock(ChannelDemo.class))
            .withBean(AgentFactory.class, () -> {
                AgentFactory factory = mock(AgentFactory.class);
                when(factory.create(any())).thenReturn(mock(HarnessAgent.class));
                return factory;
            });

    @Test
    void disabledByDefaultShouldNotRegisterRunnerOrDemoAgent() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(AgentDemoRunner.class);
            assertThat(context).doesNotHaveBean(HarnessAgent.class);
        });
    }

    @Test
    void explicitlyDisabledShouldNotRegisterRunnerOrDemoAgent() {
        contextRunner
                .withPropertyValues("demo.runner.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(AgentDemoRunner.class);
                    assertThat(context).doesNotHaveBean(HarnessAgent.class);
                });
    }

    @Test
    void enabledShouldRegisterRunnerAndDemoAgent() {
        contextRunner
                .withPropertyValues("demo.runner.enabled=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(AgentDemoRunner.class);
                    // DemoAgentConfiguration 需要 AgentFactory 返回演示 Agent，这里用 mock 顶替。
                    assertThat(context).hasSingleBean(HarnessAgent.class);
                });
    }

    /** 导入被测的两个演示组件；{@code @Import} 会让 {@code @ConditionalOnProperty} 正常生效。 */
    @Configuration(proxyBeanMethods = false)
    @Import({AgentDemoRunner.class, DemoAgentConfiguration.class})
    static class ImportConfiguration {
    }
}
