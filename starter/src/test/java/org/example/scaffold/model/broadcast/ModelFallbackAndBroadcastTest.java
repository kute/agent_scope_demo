package org.example.scaffold.model.broadcast;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.model.Model;
import java.util.concurrent.CompletableFuture;
import org.example.scaffold.model.provider.ModelProvider;
import org.example.scaffold.model.runtime.FallbackModelHolder;
import org.example.scaffold.properties.ModelBroadcastProperties;
import org.example.scaffold.properties.ModelFallbackProperties;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;

/** 模型回退与 Kafka 广播测试：配置校验、事件载荷与发送。 */
class ModelFallbackAndBroadcastTest {

    @Test
    void fallbackHolderShouldValidateAndBuildModel() {
        ModelFallbackProperties disabled = new ModelFallbackProperties();
        assertFalse(new FallbackModelHolder(disabled, mock(ModelProvider.class)).isConfigured());

        ModelFallbackProperties missing = new ModelFallbackProperties();
        missing.setEnabled(true);
        assertThrows(IllegalStateException.class,
                () -> new FallbackModelHolder(missing, mock(ModelProvider.class)));

        ModelFallbackProperties enabled = new ModelFallbackProperties();
        enabled.setEnabled(true);
        enabled.setProvider("openai");
        enabled.setModelName("gpt-fallback");
        enabled.setApiKey("sk-test");
        ModelProvider provider = mock(ModelProvider.class);
        Model model = mock(Model.class);
        when(provider.create(eq("openai"), eq("gpt-fallback"), any(), anyBoolean(), eq("sk-test")))
                .thenReturn(model);
        FallbackModelHolder holder = new FallbackModelHolder(enabled, provider);
        assertTrue(holder.isConfigured());
        assertEquals(model, holder.model());
        verify(provider).validate(eq("openai"), eq("gpt-fallback"), any());
    }

    @Test
    void eventShouldContainOnlyMetadata() {
        ModelConfigEvent event = ModelConfigEvent.now("SAVE");
        assertNotNull(event.eventId());
        assertEquals("SAVE", event.action());
        assertTrue(event.occurredAt() > 0);
        assertNotNull(event.sourceNode());
    }

    @Test
    void kafkaBroadcasterShouldPublishJsonEvent() {
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, String> template = mock(KafkaTemplate.class);
        when(template.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(null));
        ModelBroadcastProperties properties = new ModelBroadcastProperties();
        properties.setTopic("agent.model.config.events");
        KafkaModelConfigBroadcaster broadcaster =
                new KafkaModelConfigBroadcaster(template, new ObjectMapper(), properties);

        broadcaster.publish(new ModelConfigEvent("e-1", "SAVE", 123L, "node-a"));

        verify(template).send(eq("agent.model.config.events"), eq("e-1"),
                org.mockito.ArgumentMatchers.contains("\"action\":\"SAVE\""));
    }
}
