package org.example.scaffold.model.runtime;

import io.agentscope.core.message.Msg;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.example.scaffold.model.config.ModelConfig;
import reactor.core.publisher.Flux;

/**
 * 可原子替换底层模型的可重载 {@link Model}。
 *
 * <p>{@code HarnessAgent} 在启动时创建并长期持有本 Bean；运行期模型配置刷新时，
 * {@link org.example.scaffold.model.service.ModelConfigService} 先完成新配置读取、校验与模型构建，再通过 {@link #swap(Active)}
 * 原子替换内部委托。刷新失败不会影响当前正在使用的模型。
 *
 * <p>当前处于离线（未配置可用模型）时，元信息方法返回中性值，
 * 真正调用 {@link #stream} 会抛出带配置指引的异常。
 */
public class ReloadableModel implements Model {

    /** 不可变快照：模型配置与对应客户端一起切换，读侧不会看到半更新状态。 */
    public record Active(ModelConfig config, Model model) {
    }

    private final AtomicReference<Active> active = new AtomicReference<>();

    /** 原子替换当前生效的模型；传 {@code null} 表示切换为未配置状态。 */
    public void swap(Active next) {
        active.set(next);
    }

    /** 返回当前生效的模型快照；未配置时为空。 */
    public Optional<Active> active() {
        return Optional.ofNullable(active.get());
    }

    /** 当前生效的模型配置；未配置时为空。 */
    public Optional<ModelConfig> currentConfig() {
        return active().map(Active::config);
    }

    /** 当前是否已有可用的模型客户端。 */
    public boolean isConfigured() {
        return active.get() != null;
    }

    private Model delegate() {
        Active current = active.get();
        if (current == null) {
            throw new IllegalStateException(
                    "模型尚未配置：请先在 agentscope_model_config 表中启用模型配置，或设置 demo.model.api-key");
        }
        return current.model();
    }

    @Override
    public Flux<ChatResponse> stream(
            List<Msg> messages, List<ToolSchema> tools, GenerateOptions options) {
        return delegate().stream(messages, tools, options);
    }

    @Override
    public String getModelName() {
        Active current = active.get();
        return current == null ? "unconfigured" : current.model().getModelName();
    }

    @Override
    public boolean supportsNativeStructuredOutput() {
        Active current = active.get();
        return current != null && current.model().supportsNativeStructuredOutput();
    }

    @Override
    public boolean supportsNativeStructuredOutputWithTools() {
        Active current = active.get();
        return current != null && current.model().supportsNativeStructuredOutputWithTools();
    }

    @Override
    public boolean supportsToolChoiceSpecific() {
        Active current = active.get();
        return current != null && current.model().supportsToolChoiceSpecific();
    }

    @Override
    public int getContextWindowSize() {
        Active current = active.get();
        return current == null ? 0 : current.model().getContextWindowSize();
    }
}
