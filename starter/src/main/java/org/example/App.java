package org.example;

import org.example.scaffold.properties.AgentProperties;
import org.example.scaffold.properties.ModelProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * Spring Boot 启动类：AgentScope 2.0.5 演示应用入口。
 *
 * <p>所有组件均交给 Spring 容器管理，Agent 装配遵循 AgentScope 官方 Builder 写法：
 * <ul>
 *   <li>配置：{@link AgentProperties}（{@code demo.agent.*}）与
 *       {@link ModelProperties}（{@code demo.model.*}）通过 {@code @ConfigurationProperties} 绑定；</li>
 *   <li>模型：{@code AgentConfiguration#agentModel} 按 {@link ModelProperties} 创建 {@code Model}；</li>
 *   <li>工具 / 中间件 / 权限 / 状态存储 / HarnessAgent 均为 Spring Bean，
 *       其中 HarnessAgent 在容器关闭时自动调用 {@code close()}。</li>
 * </ul>
 *
 * <p>启动后由 {@code AgentDemoRunner}（{@code ApplicationRunner}）执行演示或交互对话。
 */
@SpringBootApplication
@EnableConfigurationProperties({AgentProperties.class, ModelProperties.class})
public class App {

    public static void main(String[] args) {
        SpringApplication.run(App.class, args);
    }
}
