package org.example.scaffold.channel;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.List;
import org.example.scaffold.properties.ChannelProperties;
import org.example.scaffold.runtime.AgentFactory;
import org.junit.jupiter.api.Test;

/** 渠道网关生命周期测试：配置校验与空配置降级。 */
class ChannelGatewayLifecycleTest {

    @Test
    void shouldValidateChannelConfigBeforeCreatingAgents() {
        AgentFactory factory = mock(AgentFactory.class);

        ChannelProperties duplicate = new ChannelProperties();
        ChannelProperties.Channel first = channel("c1", "feishu");
        ChannelProperties.Channel second = channel("c1", "dingtalk");
        duplicate.setChannels(List.of(first, second));
        assertThrows(IllegalArgumentException.class,
                () -> new ChannelGatewayLifecycle(factory, duplicate).start());

        ChannelProperties unsupported = new ChannelProperties();
        unsupported.setChannels(List.of(channel("c1", "slack")));
        assertThrows(IllegalArgumentException.class,
                () -> new ChannelGatewayLifecycle(factory, unsupported).start());

        verifyNoInteractions(factory);
    }

    @Test
    void shouldSkipGatewayWhenNoChannelConfigured() {
        AgentFactory factory = mock(AgentFactory.class);
        ChannelProperties properties = new ChannelProperties();
        ChannelGatewayLifecycle lifecycle = new ChannelGatewayLifecycle(factory, properties);

        lifecycle.start();

        assertTrue(lifecycle.isRunning());
        lifecycle.stop();
        assertFalse(lifecycle.isRunning());
        verifyNoInteractions(factory);
    }

    private static ChannelProperties.Channel channel(String id, String type) {
        ChannelProperties.Channel channel = new ChannelProperties.Channel();
        channel.setId(id);
        channel.setType(type);
        return channel;
    }
}
