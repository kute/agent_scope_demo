package org.example.scaffold.model.provider;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import io.agentscope.core.model.Model;
import io.agentscope.extensions.model.dashscope.DashScopeChatModel;
import io.agentscope.extensions.model.openai.OpenAIChatModel;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

class ModelProviderTest {

    private ModelProvider modelProvider() {
        return new ModelProvider(List.of(new DashScopeModelStrategy(), new OpenAiModelStrategy()));
    }

    @Test
    void strategyComponentsShouldBeDiscoveredWithoutExplicitBeanDeclaration() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.scan(ModelStrategy.class.getPackageName());
            context.refresh();
            List<String> providers = context.getBeansOfType(ModelStrategy.class)
                    .values()
                    .stream()
                    .map(ModelStrategy::provider)
                    .toList();
            assertTrue(providers.containsAll(List.of("dashscope", "openai")));
        }
    }

    @Test
    void identicalConfigShouldReuseOnlyCurrentProviderInstanceCache() {
        ModelProvider provider = modelProvider();
        Model first = provider.create(" DASHSCOPE ", " qwen-plus ", "", true, "sk-test-key");
        Model second = provider.create("dashscope", "qwen-plus", null, true, "sk-test-key");
        Model changed = provider.create("dashscope", "qwen-max", "", true, "sk-test-key");
        Model anotherProvider = modelProvider()
                .create("dashscope", "qwen-plus", "", true, "sk-test-key");

        assertInstanceOf(DashScopeChatModel.class, first);
        assertSame(first, second);
        assertNotSame(first, changed);
        assertNotSame(first, anotherProvider);
    }

    @Test
    void openAiStrategyShouldBuildClientAndRequireBaseUrl() {
        ModelProvider provider = modelProvider();
        Model model = provider.create(
                "openai", "gpt-4.1-mini", "https://api.openai.com/v1", false, "sk-test-key");
        assertInstanceOf(OpenAIChatModel.class, model);

        IllegalArgumentException error = assertThrows(
                IllegalArgumentException.class,
                () -> provider.create("openai", "gpt-4.1-mini", "", false, "sk-test-key"));
        assertTrue(error.getMessage().contains("base-url"));
    }

    @Test
    void customStrategyShouldBeRegisteredWithoutChangingProvider() {
        Model expected = mock(Model.class);
        ModelStrategy custom = new ModelStrategy() {
            @Override
            public String provider() {
                return "custom";
            }

            @Override
            public Model create(String modelName, String baseUrl, boolean stream, String apiKey) {
                return expected;
            }
        };
        ModelProvider provider = new ModelProvider(List.of(custom));

        assertSame(expected, provider.create("custom", "custom-model", "", false, "sk-test-key"));
    }

    @Test
    void unsupportedProviderShouldListRegisteredStrategies() {
        IllegalArgumentException error = assertThrows(
                IllegalArgumentException.class,
                () -> modelProvider().create("unknown", "model", "", true, "sk-test-key"));
        assertTrue(error.getMessage().contains("dashscope、openai"));
    }
}
