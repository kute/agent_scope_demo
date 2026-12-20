package org.example.scaffold.admin;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;

/**
 * 管理后台配置服务：把键值存储包装成带类型的运行时覆盖项。
 *
 * <p>覆盖项清单：
 * <ul>
 *   <li>{@code system_prompt}：系统提示词；为空表示回退到 {@code demo.agent.system-prompt}；</li>
 *   <li>{@code compaction_enabled} / {@code compaction_trigger_messages} / {@code compaction_keep_messages}：压缩策略；</li>
 *   <li>{@code disabled_tools} / {@code disabled_skills}：被禁用的工具与技能名称集合（JSON 数组）。</li>
 * </ul>
 *
 * <p>所有覆盖项都在每次创建 Agent 时读取，因此管理页保存后**下一次 run 即生效**，无需重启。
 */
@Slf4j
public class AdminConfigService {

    /** 系统提示词覆盖键。 */
    public static final String KEY_SYSTEM_PROMPT = "system_prompt";
    /** 压缩开关覆盖键。 */
    public static final String KEY_COMPACTION_ENABLED = "compaction_enabled";
    /** 压缩触发消息数覆盖键。 */
    public static final String KEY_COMPACTION_TRIGGER = "compaction_trigger_messages";
    /** 压缩保留消息数覆盖键。 */
    public static final String KEY_COMPACTION_KEEP = "compaction_keep_messages";
    /** 禁用工具集合键。 */
    public static final String KEY_DISABLED_TOOLS = "disabled_tools";
    /** 禁用技能集合键。 */
    public static final String KEY_DISABLED_SKILLS = "disabled_skills";

    private final AdminConfigStore store;
    private final ObjectMapper objectMapper;

    /**
     * 创建配置服务。
     *
     * @param store        配置存储
     * @param objectMapper JSON 序列化器
     */
    public AdminConfigService(AdminConfigStore store, ObjectMapper objectMapper) {
        this.store = store;
        this.objectMapper = objectMapper;
    }

    /** 系统提示词覆盖；未配置时为空。 */
    public Optional<String> systemPrompt() {
        return store.find(KEY_SYSTEM_PROMPT).filter(value -> !value.isBlank());
    }

    /**
     * 保存系统提示词覆盖；空白表示删除覆盖并回退到配置文件默认值。
     *
     * @param systemPrompt 系统提示词
     */
    public void saveSystemPrompt(String systemPrompt) {
        if (systemPrompt == null || systemPrompt.isBlank()) {
            store.delete(KEY_SYSTEM_PROMPT);
            return;
        }
        store.save(KEY_SYSTEM_PROMPT, systemPrompt);
    }

    /** 压缩开关覆盖；未配置时为空。 */
    public Optional<Boolean> compactionEnabled() {
        return store.find(KEY_COMPACTION_ENABLED).map(Boolean::parseBoolean);
    }

    /** 压缩触发消息数覆盖。 */
    public Optional<Integer> compactionTriggerMessages() {
        return readInt(KEY_COMPACTION_TRIGGER);
    }

    /** 压缩保留消息数覆盖。 */
    public Optional<Integer> compactionKeepMessages() {
        return readInt(KEY_COMPACTION_KEEP);
    }

    /**
     * 保存压缩策略覆盖；传 {@code null} 的字段表示删除该覆盖项。
     *
     * @param enabled        是否启用压缩
     * @param triggerMessages 触发消息数
     * @param keepMessages   保留消息数
     */
    public void saveCompaction(Boolean enabled, Integer triggerMessages, Integer keepMessages) {
        saveOrDelete(KEY_COMPACTION_ENABLED, enabled == null ? null : String.valueOf(enabled));
        saveOrDelete(KEY_COMPACTION_TRIGGER, triggerMessages == null ? null : String.valueOf(triggerMessages));
        saveOrDelete(KEY_COMPACTION_KEEP, keepMessages == null ? null : String.valueOf(keepMessages));
    }

    /** 被禁用的工具名称集合。 */
    public Set<String> disabledTools() {
        return readNameSet(KEY_DISABLED_TOOLS);
    }

    /** 被禁用的技能名称集合。 */
    public Set<String> disabledSkills() {
        return readNameSet(KEY_DISABLED_SKILLS);
    }

    /**
     * 保存禁用工具集合；空集合表示删除覆盖（全部启用）。
     *
     * @param names 工具名称集合
     */
    public void saveDisabledTools(Set<String> names) {
        saveNameSet(KEY_DISABLED_TOOLS, names);
    }

    /**
     * 保存禁用技能集合；空集合表示删除覆盖（全部启用）。
     *
     * @param names 技能名称集合
     */
    public void saveDisabledSkills(Set<String> names) {
        saveNameSet(KEY_DISABLED_SKILLS, names);
    }

    private Optional<Integer> readInt(String key) {
        return store.find(key).flatMap(value -> {
            try {
                return Optional.of(Integer.parseInt(value.trim()));
            } catch (NumberFormatException e) {
                log.warn("[admin] 配置项不是合法整数，已忽略：key={}", key);
                return Optional.empty();
            }
        });
    }

    private Set<String> readNameSet(String key) {
        Optional<String> raw = store.find(key);
        if (raw.isEmpty() || raw.get().isBlank()) {
            return Set.of();
        }
        try {
            return new LinkedHashSet<>(objectMapper.readValue(
                    raw.get(), new TypeReference<java.util.List<String>>() {}));
        } catch (Exception e) {
            log.warn("[admin] 配置项不是合法 JSON 数组，已忽略：key={}", key);
            return Set.of();
        }
    }

    private void saveNameSet(String key, Set<String> names) {
        if (names == null || names.isEmpty()) {
            store.delete(key);
            return;
        }
        try {
            store.save(key, objectMapper.writeValueAsString(new java.util.ArrayList<>(names)));
        } catch (Exception e) {
            throw new IllegalStateException("保存管理后台配置失败: " + key, e);
        }
    }

    private void saveOrDelete(String key, String value) {
        if (value == null) {
            store.delete(key);
            return;
        }
        store.save(key, value);
    }
}
