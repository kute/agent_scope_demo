package org.example.scaffold.channel;

import io.agentscope.extensions.channel.dingtalk.DingTalkCallbackController;
import io.agentscope.extensions.channel.feishu.FeishuCallbackController;
import io.agentscope.extensions.channel.github.GitHubWebhookController;
import io.agentscope.extensions.channel.gitlab.GitLabWebhookController;
import io.agentscope.extensions.channel.wecom.WeComCallbackController;
import org.example.scaffold.properties.ChannelProperties;
import org.example.scaffold.runtime.AgentFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 渠道适配装配：开启后注册网关生命周期组件与五种官方回调控制器。
 *
 * <p>回调路径位于 {@code /api/channels/**}，需要在鉴权白名单中放行；渠道自身完成验签/解密。
 * 控制器通过无参构造绑定各渠道的单例注册表，因此仅在网关启动对应渠道后才处理回调。
 */
@Configuration
public class ChannelConfiguration {

    /** 创建渠道网关生命周期组件。 */
    @Bean
    @ConditionalOnProperty(prefix = "demo.channel", name = "enabled", havingValue = "true")
    public ChannelGatewayLifecycle channelGatewayLifecycle(
            AgentFactory agentFactory, ChannelProperties properties) {
        return new ChannelGatewayLifecycle(agentFactory, properties);
    }

    /** 注册飞书回调控制器。 */
    @Bean
    @ConditionalOnProperty(prefix = "demo.channel", name = "enabled", havingValue = "true")
    public FeishuCallbackController feishuCallbackController() {
        return new FeishuCallbackController();
    }

    /** 注册钉钉回调控制器。 */
    @Bean
    @ConditionalOnProperty(prefix = "demo.channel", name = "enabled", havingValue = "true")
    public DingTalkCallbackController dingTalkCallbackController() {
        return new DingTalkCallbackController();
    }

    /** 注册 GitHub Webhook 控制器。 */
    @Bean
    @ConditionalOnProperty(prefix = "demo.channel", name = "enabled", havingValue = "true")
    public GitHubWebhookController gitHubWebhookController() {
        return new GitHubWebhookController();
    }

    /** 注册 GitLab Webhook 控制器。 */
    @Bean
    @ConditionalOnProperty(prefix = "demo.channel", name = "enabled", havingValue = "true")
    public GitLabWebhookController gitLabWebhookController() {
        return new GitLabWebhookController();
    }

    /** 注册企业微信回调控制器。 */
    @Bean
    @ConditionalOnProperty(prefix = "demo.channel", name = "enabled", havingValue = "true")
    public WeComCallbackController weComCallbackController() {
        return new WeComCallbackController();
    }
}
