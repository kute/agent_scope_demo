package org.example.scaffold.channel;

import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.gateway.GatewayBootstrap;
import io.agentscope.harness.agent.gateway.channel.Channel;
import io.agentscope.harness.agent.gateway.channel.ChannelConfig;
import io.agentscope.extensions.channel.dingtalk.DingTalkChannel;
import io.agentscope.extensions.channel.feishu.FeishuChannel;
import io.agentscope.extensions.channel.github.GitHubChannel;
import io.agentscope.extensions.channel.gitlab.GitLabChannel;
import io.agentscope.extensions.channel.wecom.WeComChannel;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.properties.ChannelProperties;
import org.example.scaffold.runtime.AgentFactory;
import org.example.scaffold.runtime.contract.AgentCommand;
import org.springframework.context.SmartLifecycle;

/**
 * 外部渠道网关生命周期：启动时创建路由 Agent 与官方 Channel 适配器并启动网关，关闭时统一释放。
 *
 * <p>支持飞书、钉钉、GitHub、GitLab、企业微信五种渠道；每个渠道通过 {@code options} 透传平台参数。
 * 回调控制器由 {@code ChannelConfiguration} 按配置条件注册，渠道自身负责验签与解密。
 */
@Slf4j
public class ChannelGatewayLifecycle implements SmartLifecycle {

    private final AgentFactory agentFactory;
    private final ChannelProperties properties;
    private volatile GatewayBootstrap bootstrap;
    private final List<HarnessAgent> agents = new ArrayList<>();
    private volatile boolean running;

    /**
     * 创建渠道网关生命周期组件。
     *
     * @param agentFactory Agent 工厂
     * @param properties   渠道配置
     */
    public ChannelGatewayLifecycle(AgentFactory agentFactory, ChannelProperties properties) {
        this.agentFactory = agentFactory;
        this.properties = properties;
    }

    @Override
    public synchronized void start() {
        if (running) {
            return;
        }
        List<ChannelProperties.Channel> configured = properties.getChannels();
        if (configured == null || configured.isEmpty()) {
            log.warn("[channel] 已启用渠道适配但未配置任何渠道，跳过网关启动");
            running = true;
            return;
        }
        validate(configured);
        try {
            GatewayBootstrap.Builder builder = GatewayBootstrap.builder();
            Map<String, HarnessAgent> agentMap = new LinkedHashMap<>();
            for (ChannelProperties.Channel channel : configured) {
                String agentId = channel.getAgentId();
                if (!agentMap.containsKey(agentId)) {
                    HarnessAgent agent = agentFactory.create(new AgentCommand(
                            "channel-agent-" + agentId,
                            "channel-" + agentId,
                            "channel",
                            "",
                            null,
                            List.of(),
                            List.of()));
                    agentMap.put(agentId, agent);
                    agents.add(agent);
                }
            }
            String mainAgentId = agentMap.keySet().iterator().next();
            builder.mainAgent(mainAgentId);
            agentMap.forEach(builder::agent);
            List<Channel> channels = new ArrayList<>(configured.size());
            for (ChannelProperties.Channel channel : configured) {
                channels.add(createChannel(channel));
            }
            builder.channel(channels.toArray(new Channel[0]));
            this.bootstrap = builder.build().start();
            this.running = true;
            log.info("[channel] 渠道网关已启动：channels={}，agents={}",
                    channels.size(), agentMap.size());
        } catch (RuntimeException e) {
            // 启动失败时释放已创建的 Agent，避免 SmartLifecycle 启动异常后遗留资源。
            closeAgents();
            throw e;
        }
    }

    @Override
    public synchronized void stop() {
        running = false;
        GatewayBootstrap current = bootstrap;
        bootstrap = null;
        if (current != null) {
            try {
                current.stop();
            } catch (Exception e) {
                log.warn("[channel] 渠道网关停止失败：{}", e.getClass().getSimpleName());
            }
        }
        closeAgents();
    }

    /** 关闭并清空已创建的渠道 Agent。 */
    private void closeAgents() {
        for (HarnessAgent agent : agents) {
            try {
                agent.close();
            } catch (Exception e) {
                log.warn("[channel] 渠道 Agent 关闭失败：{}", e.getClass().getSimpleName());
            }
        }
        agents.clear();
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        return Integer.MIN_VALUE + 200;
    }

    /** 校验渠道配置：id 唯一、类型受支持、agentId 非空。 */
    private void validate(List<ChannelProperties.Channel> channels) {
        Set<String> ids = new HashSet<>();
        for (ChannelProperties.Channel channel : channels) {
            if (channel == null) {
                throw new IllegalArgumentException("渠道配置不能为空");
            }
            String id = channel.getId();
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("渠道 id 不能为空");
            }
            if (!ids.add(id)) {
                throw new IllegalArgumentException("渠道 id 重复：" + id);
            }
            String type = channel.getType() == null
                    ? ""
                    : channel.getType().trim().toLowerCase(Locale.ROOT);
            if (!Set.of("feishu", "dingtalk", "github", "gitlab", "wecom").contains(type)) {
                throw new IllegalArgumentException(
                        "渠道 " + id + " 的类型不支持：" + channel.getType()
                                + "（仅支持 feishu / dingtalk / github / gitlab / wecom）");
            }
            if (channel.getAgentId() == null || channel.getAgentId().isBlank()) {
                throw new IllegalArgumentException("渠道 " + id + " 的 agentId 不能为空");
            }
        }
    }

    /** 按类型调用官方适配器的 fromProperties 构建渠道实例。 */
    private Channel createChannel(ChannelProperties.Channel channel) {
        String id = channel.getId();
        String type = channel.getType().trim().toLowerCase(Locale.ROOT);
        ChannelConfig config = ChannelConfig.of(id, channel.getAgentId());
        Map<String, Object> options = channel.getOptions() == null
                ? Map.of()
                : channel.getOptions();
        try {
            return switch (type) {
                case "feishu" -> FeishuChannel.fromProperties(id, config, options);
                case "dingtalk" -> DingTalkChannel.fromProperties(id, config, options);
                case "github" -> GitHubChannel.fromProperties(id, config, options);
                case "gitlab" -> GitLabChannel.fromProperties(id, config, options);
                case "wecom" -> WeComChannel.fromProperties(id, config, options);
                default -> throw new IllegalArgumentException("不支持的渠道类型：" + type);
            };
        } catch (RuntimeException e) {
            throw new IllegalStateException("创建渠道失败：id=" + id + "，type=" + type, e);
        }
    }
}
