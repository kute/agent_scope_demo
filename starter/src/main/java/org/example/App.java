package org.example;

import org.example.scaffold.properties.AgentProperties;
import org.example.scaffold.properties.AuthProperties;
import org.example.scaffold.properties.CompactionProperties;
import org.example.scaffold.properties.ModelCryptoProperties;
import org.example.scaffold.properties.ModelProperties;
import org.example.scaffold.properties.ObservabilityProperties;
import org.example.scaffold.properties.ResilienceProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * Spring Boot 启动类：AgentScope 2.0.5 演示应用入口。
 *
 * <p>所有组件均交给 Spring 容器管理，Agent 装配遵循 AgentScope 官方 Builder 写法：
 * <ul>
 *   <li>配置：{@link AgentProperties}（{@code demo.agent.*}）与
 *       {@link ModelProperties}（{@code demo.model.*}，模型兜底配置）通过 {@code @ConfigurationProperties} 绑定；
 *       模型 API Key 加解密配置由 {@link ModelCryptoProperties}（{@code agentscope.model.crypto.*}）绑定；</li>
 *   <li>模型：{@code ModelConfiguration} 负责从数据库 {@code agentscope_model_config} / Spring 配置加载并初始化
 *       {@code ReloadableModel}，支持运行期刷新；</li>
 *   <li>工具 / 中间件 / 权限 / 状态存储 / HarnessAgent 均为 Spring Bean，
 *       其中 HarnessAgent 在容器关闭时自动调用 {@code close()}。</li>
 * </ul>
 *
 * <p>启动后默认<b>不</b>执行任何演示：命令行演示运行器 {@code AgentDemoRunner} 与演示用长驻 Agent
 * 仅在 {@code demo.runner.enabled=true} 时注册；关闭时应用只提供 HTTP API、聊天页面与 Worker 执行链路。
 */
@SpringBootApplication
@EnableConfigurationProperties({
        AgentProperties.class,
        CompactionProperties.class,
        ResilienceProperties.class,
        ObservabilityProperties.class,
        AuthProperties.class,
        ModelProperties.class,
        ModelCryptoProperties.class
})
public class App {

    public static void main(String[] args) {
        SpringApplication.run(App.class, args);
    }
}
