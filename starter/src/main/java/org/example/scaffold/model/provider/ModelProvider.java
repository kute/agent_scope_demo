package org.example.scaffold.model.provider;

import io.agentscope.core.model.Model;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.model.config.ModelConfig;

/**
 * 模型客户端工厂与节点内缓存：通过策略注册表创建具体厂商客户端，相同配置复用同一实例。
 *
 * <p>缓存键包含 API Key 的 SHA-256 摘要，避免暴露明文；{@link Model} 仅保存在当前进程内，
 * 不序列化到分布式缓存。多节点共享数据库配置，但各自创建并缓存本节点的客户端。
 */
@Slf4j
public class ModelProvider {

    private record CacheKey(
            String provider, String baseUrl, String modelName, boolean stream, String apiKeyHash) {
    }

    private final ConcurrentMap<CacheKey, Model> cache = new ConcurrentHashMap<>();
    private final Map<String, ModelStrategy> strategies;

    /**
     * 使用外部策略列表初始化注册表；Spring 环境自动注入全部 {@link ModelStrategy} Bean。
     */
    public ModelProvider(List<ModelStrategy> strategies) {
        if (strategies == null || strategies.isEmpty()) {
            throw new IllegalArgumentException("模型策略不能为空");
        }
        Map<String, ModelStrategy> registry = new TreeMap<>();
        for (ModelStrategy strategy : strategies) {
            String provider = normalize(strategy.provider()).toLowerCase(Locale.ROOT);
            if (provider.isEmpty()) {
                throw new IllegalArgumentException("模型策略的 provider 不能为空");
            }
            if (registry.putIfAbsent(provider, strategy) != null) {
                throw new IllegalArgumentException("重复的模型策略: " + provider);
            }
        }
        this.strategies = Collections.unmodifiableMap(registry);
        log.info("[model] 模型策略注册表初始化完成：providers={}", this.strategies.keySet());
    }

    /**
     * 根据已解析配置获取或创建模型客户端。
     */
    public Model create(ModelConfig config) {
        if (config == null) {
            throw new IllegalArgumentException("模型配置不能为空");
        }
        return create(
                config.provider(),
                config.modelName(),
                config.baseUrl(),
                config.stream(),
                config.apiKey());
    }

    /**
     * 仅校验厂商是否已注册，保持配置入口的快速失败语义。
     */
    public void validateProvider(String provider) {
        strategy(normalize(provider).toLowerCase(Locale.ROOT));
    }

    /**
     * 校验厂商是否受支持、模型名称及厂商特有配置。
     */
    public void validate(String provider, String modelName, String baseUrl) {
        String normalizedProvider = normalize(provider).toLowerCase(Locale.ROOT);
        ModelStrategy strategy = strategy(normalizedProvider);
        validate(strategy, normalize(modelName), normalize(baseUrl));
    }

    /**
     * 按显式参数获取或创建当前节点内的模型客户端。
     */
    public Model create(
            String provider,
            String modelName,
            String baseUrl,
            boolean stream,
            String apiKey) {
        String normalizedProvider = normalize(provider).toLowerCase(Locale.ROOT);
        String normalizedModelName = normalize(modelName);
        String normalizedBaseUrl = normalize(baseUrl);
        String normalizedApiKey = normalize(apiKey);
        ModelStrategy strategy = strategy(normalizedProvider);
        validate(strategy, normalizedModelName, normalizedBaseUrl);
        CacheKey key = new CacheKey(
                normalizedProvider,
                normalizedBaseUrl,
                normalizedModelName,
                stream,
                sha256(normalizedApiKey));
        return cache.computeIfAbsent(key, ignored -> {
            Model model = strategy.create(
                    normalizedModelName, normalizedBaseUrl, stream, normalizedApiKey);
            log.info(
                    "[model] 本地模型客户端初始化完成：provider={}，modelName={}，baseUrl={}，stream={}",
                    normalizedProvider,
                    normalizedModelName,
                    normalizedBaseUrl.isEmpty() ? "(默认)" : normalizedBaseUrl,
                    stream);
            return model;
        });
    }

    private static void validate(ModelStrategy strategy, String modelName, String baseUrl) {
        if (modelName.isEmpty()) {
            throw new IllegalArgumentException("模型名称不能为空");
        }
        strategy.validate(baseUrl);
    }

    private ModelStrategy strategy(String provider) {
        ModelStrategy strategy = strategies.get(provider);
        if (strategy == null) {
            throw new IllegalArgumentException(
                    "不支持的模型提供方: " + provider + "（支持: " + String.join("、", strategies.keySet()) + "）");
        }
        return strategy;
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim();
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
