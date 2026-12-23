package org.example.scaffold.model.service;

import java.net.URI;
import java.util.Locale;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.common.crypto.SensitiveTextCipher;
import org.example.scaffold.model.broadcast.ModelConfigBroadcaster;
import org.example.scaffold.model.broadcast.ModelConfigEvent;
import org.example.scaffold.model.config.ModelConfig;
import org.example.scaffold.model.persistence.ModelConfigStore;
import org.example.scaffold.model.persistence.StoredModelConfig;
import org.example.scaffold.model.provider.ModelProvider;
import org.example.scaffold.model.runtime.ReloadableModel;
import org.example.scaffold.properties.ModelProperties;

/**
 * 模型配置服务：启动时从数据库加载配置并与 {@code demo.model.*} 兜底合并，支持运行期热刷新。
 *
 * <p>合并规则：
 * <ol>
 *   <li>数据库存在启用记录（{@code id=1, enabled=1}）时优先，空字段按字段继承兜底配置；</li>
 *   <li>无启用记录时整体回退到 {@code demo.model.*}；</li>
 *   <li>合并后没有 API Key 时保持离线状态，不构建模型客户端。</li>
 * </ol>
 *
 * <p>线程安全：写操作（保存 / 删除 / 刷新）串行执行；读取当前状态无锁，模型切换由
 * {@link ReloadableModel} 原子完成。刷新或保存失败不会影响当前已生效的模型。
 */
@Slf4j
public class ModelConfigService {

    private static final String DEFAULT_PROVIDER = "dashscope";

    private final ModelProperties fallback;
    private final ModelConfigStore store;
    private final SensitiveTextCipher cipher;
    private final ModelProvider modelProvider;
    private final ReloadableModel reloadableModel;
    /** 配置变更广播器（可选）；为空时不广播。 */
    private volatile ModelConfigBroadcaster broadcaster;

    /** 构造即执行启动加载；配置非法、密文无法解密或表缺失时快速失败。 */
    public ModelConfigService(
            ModelProperties fallback,
            ModelConfigStore store,
            SensitiveTextCipher cipher,
            ModelProvider modelProvider,
            ReloadableModel reloadableModel) {
        this.fallback = fallback;
        this.store = store;
        this.cipher = cipher;
        this.modelProvider = modelProvider;
        this.reloadableModel = reloadableModel;
        load(true);
    }

    /**
     * 注入配置变更广播器（可选）。
     *
     * @param broadcaster 广播器，可为空
     */
    public void setBroadcaster(ModelConfigBroadcaster broadcaster) {
        this.broadcaster = broadcaster;
    }

    /** 当前是否已有可用的模型客户端（供入口判断离线模式）。 */
    public boolean hasActiveModel() {
        return reloadableModel.isConfigured();
    }

    /** 当前生效的模型配置；离线时为空。 */
    public Optional<ModelConfig> currentConfig() {
        return reloadableModel.currentConfig();
    }

    /**
     * 重新读取数据库并原子切换当前节点模型；失败时保留旧模型并抛出异常。
     *
     * <p>多节点环境由配置变更消息触发各节点分别执行本方法；重复消息可安全重读数据库最新配置，
     * 但消息发布、消费确认与重试由具体 MQ 适配层负责。
     */
    public synchronized void refresh() {
        load(false);
        publish("REFRESH");
    }

    /**
     * 仅刷新本节点模型，不重新广播事件；供 Kafka 广播消费者调用，避免循环广播。
     */
    public synchronized void refreshLocal() {
        load(false);
    }

    /**
     * 保存默认模型配置并立即切换生效模型。
     *
     * <p>API Key 非空时加密入库；为空时保留已有密文；{@code clearApiKey=true} 时清除密文并改为继承兜底 Key。
     * 新配置会先完成合并、校验与模型构建，再写库并切换；写库失败不会影响当前模型。
     */
    public synchronized Optional<ModelConfig> saveConfig(ModelConfigInput input) {
        if (input == null) {
            throw new IllegalArgumentException("模型配置入参不能为空");
        }
        if (input.clearApiKey() && hasText(input.apiKey())) {
            throw new IllegalArgumentException("apiKey 与 clearApiKey 不能同时设置");
        }
        StoredModelConfig existing = store.findDefault().orElse(null);
        String provider = input.provider() == null
                ? ""
                : input.provider().trim().toLowerCase(Locale.ROOT);
        if (!provider.isEmpty()) {
            modelProvider.validateProvider(provider);
        }
        String baseUrl = trimToNull(input.baseUrl());
        if (baseUrl != null) {
            validateBaseUrl(baseUrl);
        }
        String encryptedKey = resolveEncryptedKey(input, existing);
        String updatedBy = trimToNull(input.updatedBy());
        StoredModelConfig candidate = new StoredModelConfig(
                provider,
                input.modelName(),
                baseUrl,
                encryptedKey,
                input.stream(),
                input.enabled() == null || input.enabled(),
                System.currentTimeMillis(),
                updatedBy == null ? "system" : updatedBy);

        // 先解析并构建目标模型，确保非法配置不会写入数据库
        ReloadableModel.Active next = resolve(candidate.enabled() ? candidate : null);
        try {
            store.saveDefault(candidate);
        } catch (RuntimeException e) {
            log.error("[model] 保存配置失败，当前模型保持不变：{}", e.getMessage());
            throw e;
        }
        apply(next, "配置已更新");
        publish("SAVE");
        return currentConfig();
    }

    /** 删除数据库默认配置并切换回兜底配置；失败时保留旧模型并抛出异常。 */
    public synchronized Optional<ModelConfig> clearConfig() {
        try {
            store.deleteDefault();
        } catch (RuntimeException e) {
            log.error("[model] 删除数据库配置失败，当前模型保持不变：{}", e.getMessage());
            throw e;
        }
        load(false);
        publish("CLEAR");
        return currentConfig();
    }

    /** 广播一次配置变更事件；广播失败不阻断本地切换。 */
    private void publish(String action) {
        ModelConfigBroadcaster current = broadcaster;
        if (current == null) {
            return;
        }
        try {
            current.publish(ModelConfigEvent.now(action));
        } catch (RuntimeException e) {
            log.warn("[model] 配置变更广播失败，本地配置已生效：action={}，error={}",
                    action, e.getClass().getSimpleName());
        }
    }

    /** 加载数据库配置并应用；初始加载与热刷新共用，差异仅在失败日志。 */
    private void load(boolean initial) {
        try {
            apply(resolve(store.findDefault().orElse(null)), initial ? "初始化完成" : "配置已刷新");
        } catch (RuntimeException e) {
            if (initial) {
                log.error("[model] 初始化失败：{}", e.getMessage());
            } else {
                log.error("[model] 刷新失败，保留当前模型（{}）：{}", describeCurrent(), e.getMessage());
            }
            throw e;
        }
    }

    /** 将解析结果原子应用到可重载模型，并输出不含明文密钥的生效日志。 */
    private void apply(ReloadableModel.Active next, String action) {
        reloadableModel.swap(next);
        if (next == null) {
            log.info("[model] {}：无可用模型配置（数据库无启用配置且 demo.model.api-key 为空），处于离线模式", action);
            return;
        }
        ModelConfig config = next.config();
        log.info("[model] {}：source={}，provider={}，model={}，baseUrl={}，stream={}，apiKey={}",
                action,
                config.source(),
                config.provider(),
                config.modelName(),
                config.baseUrl() == null ? "(默认)" : config.baseUrl(),
                config.stream(),
                config.maskedApiKey());
    }

    /** 合并数据库行与兜底配置，校验并构建模型；返回 {@code null} 表示离线。 */
    private ReloadableModel.Active resolve(StoredModelConfig row) {
        boolean fromDb = row != null && row.enabled();
        String provider = normalizeProvider(
                firstNonBlank(fromDb ? row.provider() : null, fallback.getProvider()));
        String modelName = trimToNull(
                firstNonBlank(fromDb ? row.modelName() : null, fallback.getModelName()));
        String baseUrl = trimToNull(
                firstNonBlank(fromDb ? row.baseUrl() : null, fallback.getBaseUrl()));
        String apiKey = fromDb && hasText(row.apiKeyEncrypted())
                ? trimToNull(cipher.decrypt(row.apiKeyEncrypted()))
                : trimToNull(fallback.getApiKey());
        boolean stream = fromDb && row.stream() != null ? row.stream() : fallback.isStream();

        // 无数据库启用配置且无兜底 Key 时保持离线，兼容未配置模型也能启动的体验
        if (!fromDb && apiKey == null) {
            return null;
        }
        validate(provider, modelName, baseUrl);
        if (apiKey == null) {
            return null;
        }
        ModelConfig config = new ModelConfig(
                provider,
                modelName,
                baseUrl,
                apiKey,
                stream,
                fromDb ? ModelConfig.Source.DATABASE : ModelConfig.Source.PROPERTIES);
        return new ReloadableModel.Active(config, modelProvider.create(config));
    }

    private String resolveEncryptedKey(ModelConfigInput input, StoredModelConfig existing) {
        if (input.clearApiKey()) {
            return null;
        }
        if (hasText(input.apiKey())) {
            return cipher.encrypt(input.apiKey().trim());
        }
        return existing == null ? null : existing.apiKeyEncrypted();
    }

    private void validate(String provider, String modelName, String baseUrl) {
        modelProvider.validate(provider, modelName, baseUrl);
        if (baseUrl != null) {
            validateBaseUrl(baseUrl);
        }
    }

    private static void validateBaseUrl(String baseUrl) {
        URI uri;
        try {
            uri = URI.create(baseUrl);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("base-url 格式不合法: " + baseUrl, e);
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new IllegalArgumentException("base-url 仅支持 http / https 协议: " + baseUrl);
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new IllegalArgumentException("base-url 缺少合法主机名: " + baseUrl);
        }
    }

    private static String normalizeProvider(String raw) {
        return hasText(raw) ? raw.trim().toLowerCase(Locale.ROOT) : DEFAULT_PROVIDER;
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (hasText(value)) {
                return value.trim();
            }
        }
        return null;
    }

    private static String trimToNull(String value) {
        return hasText(value) ? value.trim() : null;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private String describeCurrent() {
        return currentConfig()
                .map(config -> config.provider() + "/" + config.modelName())
                .orElse("无");
    }
}
