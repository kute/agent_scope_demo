package org.example.scaffold.component.resilience;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.agentscope.core.model.ExecutionConfig;
import io.agentscope.harness.agent.HarnessAgent;
import java.time.Duration;
import org.example.scaffold.properties.ResilienceProperties;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Answers;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/**
 * 运行时韧性测试：配置默认值、Kafka 风格属性绑定、Builder 贡献与关闭开关。
 */
class RuntimeResilienceConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(TestConfig.class);

    @Test
    void shouldUseSafeDefaults() {
        ResilienceProperties properties = new ResilienceProperties();
        assertTrue(properties.isEnabled());
        assertEquals(Duration.ofSeconds(90), properties.getModelTimeout());
        assertEquals(2, properties.getModelMaxAttempts());
        assertEquals(Duration.ofSeconds(45), properties.getToolTimeout());
        assertEquals(1, properties.getToolMaxAttempts());
        assertTrue(properties.isPendingToolRecovery());
        assertEquals(5, properties.getIterationBudgetWarnRemaining());
        assertFalse(properties.getIterationBudgetReminder().isBlank());
    }

    @Test
    void shouldBindKebabCaseProperties() {
        contextRunner
                .withPropertyValues(
                        "demo.agent.resilience.enabled=false",
                        "demo.agent.resilience.model-timeout=12s",
                        "demo.agent.resilience.model-max-attempts=4",
                        "demo.agent.resilience.tool-timeout=5s",
                        "demo.agent.resilience.tool-max-attempts=3",
                        "demo.agent.resilience.pending-tool-recovery=false",
                        "demo.agent.resilience.iteration-budget-warn-remaining=0",
                        "demo.agent.resilience.iteration-budget-reminder=自定义提醒")
                .run(context -> {
                    ResilienceProperties properties = context.getBean(ResilienceProperties.class);
                    assertFalse(properties.isEnabled());
                    assertEquals(Duration.ofSeconds(12), properties.getModelTimeout());
                    assertEquals(4, properties.getModelMaxAttempts());
                    assertEquals(Duration.ofSeconds(5), properties.getToolTimeout());
                    assertEquals(3, properties.getToolMaxAttempts());
                    assertFalse(properties.isPendingToolRecovery());
                    assertEquals(0, properties.getIterationBudgetWarnRemaining());
                    assertEquals("自定义提醒", properties.getIterationBudgetReminder());
                });
    }

    @Test
    void shouldApplyExecutionConfigsAndPendingToolRecovery() {
        ResilienceProperties properties = new ResilienceProperties();
        properties.setModelTimeout(Duration.ofSeconds(20));
        properties.setModelMaxAttempts(3);
        properties.setToolTimeout(Duration.ofSeconds(8));
        properties.setToolMaxAttempts(1);
        properties.setPendingToolRecovery(false);

        HarnessAgent.Builder builder = mock(HarnessAgent.Builder.class, Answers.RETURNS_SELF);
        RuntimeResilienceConfiguration configuration = new RuntimeResilienceConfiguration(properties);
        configuration.extend(builder);

        ArgumentCaptor<ExecutionConfig> modelCaptor = ArgumentCaptor.forClass(ExecutionConfig.class);
        ArgumentCaptor<ExecutionConfig> toolCaptor = ArgumentCaptor.forClass(ExecutionConfig.class);
        verify(builder).modelExecutionConfig(modelCaptor.capture());
        verify(builder).toolExecutionConfig(toolCaptor.capture());
        verify(builder).enablePendingToolRecovery(false);

        ExecutionConfig modelConfig = modelCaptor.getValue();
        assertNotNull(modelConfig);
        assertEquals(Duration.ofSeconds(20), modelConfig.getTimeout());
        assertEquals(3, modelConfig.getMaxAttempts());
        assertNotNull(modelConfig.getRetryOn());
        assertTrue(modelConfig.getRetryOn().test(new java.io.IOException("临时错误")));

        ExecutionConfig toolConfig = toolCaptor.getValue();
        assertNotNull(toolConfig);
        assertEquals(Duration.ofSeconds(8), toolConfig.getTimeout());
        assertEquals(1, toolConfig.getMaxAttempts());
    }

    @Test
    void shouldNotTouchBuilderWhenDisabled() {
        ResilienceProperties properties = new ResilienceProperties();
        properties.setEnabled(false);
        HarnessAgent.Builder builder = mock(HarnessAgent.Builder.class, Answers.RETURNS_SELF);

        new RuntimeResilienceConfiguration(properties).extend(builder);

        verifyNoInteractions(builder);
    }

    @Test
    void shouldAllowRetryOnIoExceptionButNotBusinessException() {
        ResilienceProperties properties = new ResilienceProperties();
        HarnessAgent.Builder builder = mock(HarnessAgent.Builder.class, Answers.RETURNS_SELF);
        new RuntimeResilienceConfiguration(properties).extend(builder);
        ArgumentCaptor<ExecutionConfig> captor = ArgumentCaptor.forClass(ExecutionConfig.class);
        verify(builder).modelExecutionConfig(captor.capture());
        ExecutionConfig modelConfig = captor.getValue();
        assertTrue(modelConfig.getRetryOn().test(new java.io.IOException("网络抖动")));
        assertFalse(modelConfig.getRetryOn().test(new IllegalArgumentException("非法入参")));
    }

    @Configuration
    @EnableConfigurationProperties(ResilienceProperties.class)
    static class TestConfig {
    }
}
