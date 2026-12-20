package org.example.demo.init;

import io.agentscope.harness.agent.HarnessAgent;
import org.example.scaffold.runtime.AgentFactory;
import org.example.scaffold.runtime.contract.AgentCommand;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 演示用 Agent 装配：仅为命令行演示（概览、引导演示、交互对话、Channel）创建一个长期存在的
 * {@link HarnessAgent}。
 *
 * <p>与 {@code AgentDemoRunner} 共用同一开关 {@code demo.runner.enabled}（默认关闭）：
 * 关闭时既不注册演示运行器，也不创建长驻演示 Agent，避免脚手架以服务形态运行时额外占用资源。
 *
 * <p>生产请求链路不走该 Bean：Worker 每次 run 通过 {@code AgentFactory} 创建独立 Agent，
 * 并由 {@code AgentRuntime} 负责生命周期与取消。
 */
@Configuration
@ConditionalOnProperty(prefix = "demo.runner", name = "enabled", havingValue = "true")
public class DemoAgentConfiguration {

    /**
     * 演示 Agent 实例；容器关闭时自动调用 {@code close()} 释放资源。
     *
     * @param agentFactory Agent 工厂
     * @return 演示用 HarnessAgent
     */
    @Bean(destroyMethod = "close")
    public HarnessAgent demoHarnessAgent(AgentFactory agentFactory) {
        return agentFactory.create(new AgentCommand(
                "demo-run", "demo-session", "demo-user", "", null));
    }
}
