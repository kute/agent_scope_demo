package org.example.scaffold.admin;

import io.agentscope.core.skill.AgentSkill;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;

/**
 * 管理后台自定义工具与技能服务：负责入参校验、落库与运行期读取。
 *
 * <p>设计要点：
 * <ul>
 *   <li>自定义工具固定为「HTTP 调用型」，只描述一次请求（方法 / URL 模板 / 静态头 / 入参 Schema），
 *       不执行任何动态代码，避免管理页成为任意代码执行入口；</li>
 *   <li>工具名称不得与项目内置工具重名，避免行为歧义；技能允许与内置同名，运行期以数据库版本覆盖；</li>
 *   <li>运行期只读取 {@code enabled = 1} 的记录，且在每次创建 Agent 时读取，因此保存后下一次 run 即生效。</li>
 * </ul>
 */
@Slf4j
public class CustomRegistryService {

    /** 允许的 HTTP 方法。 */
    private static final Set<String> ALLOWED_METHODS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE");

    /** 名称约束：小写字母开头，允许小写字母、数字、下划线与连字符。 */
    private static final Pattern NAME_PATTERN = Pattern.compile("^[a-z][a-z0-9_-]{1,63}$");

    /** 超时上下界（毫秒）。 */
    private static final int MIN_TIMEOUT_MS = 1000;

    private static final int MAX_TIMEOUT_MS = 60_000;

    private static final int MAX_DESCRIPTION_LENGTH = 1024;

    private static final int MAX_CONTENT_LENGTH = 200_000;

    private final CustomRegistryStore store;
    private final AdminRegistryService registryService;

    /**
     * 创建服务。
     *
     * @param store           自定义资源存储
     * @param registryService 内置工具/技能注册表（用于重名校验）
     */
    public CustomRegistryService(CustomRegistryStore store, AdminRegistryService registryService) {
        this.store = store;
        this.registryService = registryService;
    }

    /** 全部自定义工具（含未启用）。 */
    public List<CustomToolDefinition> tools() {
        return store.findAllTools();
    }

    /** 已启用的自定义工具，供 AgentFactory 注册。 */
    public List<CustomToolDefinition> enabledTools() {
        return store.findEnabledTools();
    }

    /** 按名称查询自定义工具。 */
    public Optional<CustomToolDefinition> tool(String name) {
        return store.findTool(name);
    }

    /**
     * 保存自定义工具（存在则更新）。
     *
     * @param tool 工具定义
     * @return 落库后的定义
     * @throws IllegalArgumentException 入参不合法时抛出（由全局异常处理映射为 400）
     */
    public CustomToolDefinition saveTool(CustomToolDefinition tool) {
        String name = requireName(tool.name(), "工具名称");
        if (builtInToolNames().contains(name)) {
            throw new IllegalArgumentException("工具名称与项目内置工具重名，请换一个名称: " + name);
        }
        String description = requireText(tool.description(), "工具描述", MAX_DESCRIPTION_LENGTH);
        Map<String, Object> parameters = validateParameters(tool.parameters());
        String method = normalizeMethod(tool.httpMethod());
        String urlTemplate = validateUrl(tool.urlTemplate());
        Map<String, String> headers = validateHeaders(tool.headers());
        int timeoutMs = clampTimeout(tool.timeoutMs());

        CustomToolDefinition normalized = new CustomToolDefinition(
                name, description, parameters, method, urlTemplate, headers, timeoutMs, tool.enabled(), 0L);
        store.saveTool(normalized);
        log.info("[admin] 已保存自定义工具：name={}，method={}，enabled={}", name, method, tool.enabled());
        return store.findTool(name).orElse(normalized);
    }

    /**
     * 删除自定义工具。
     *
     * @param name 工具名称
     * @return 是否删除成功
     */
    public boolean deleteTool(String name) {
        boolean deleted = store.deleteTool(name);
        if (deleted) {
            log.info("[admin] 已删除自定义工具：name={}", name);
        }
        return deleted;
    }

    /** 全部自定义技能（含未启用）。 */
    public List<CustomSkillDefinition> skills() {
        return store.findAllSkills();
    }

    /** 已启用的自定义技能，供技能仓库合并。 */
    public List<CustomSkillDefinition> enabledSkills() {
        return store.findEnabledSkills();
    }

    /** 按名称查询自定义技能。 */
    public Optional<CustomSkillDefinition> skill(String name) {
        return store.findSkill(name);
    }

    /**
     * 保存自定义技能（存在则更新）。
     *
     * @param skill 技能定义
     * @return 落库后的定义
     * @throws IllegalArgumentException 入参不合法时抛出（由全局异常处理映射为 400）
     */
    public CustomSkillDefinition saveSkill(CustomSkillDefinition skill) {
        String name = requireName(skill.name(), "技能名称");
        String description = requireText(skill.description(), "技能描述", MAX_DESCRIPTION_LENGTH);
        String content = requireText(skill.content(), "技能正文", MAX_CONTENT_LENGTH);

        CustomSkillDefinition normalized =
                new CustomSkillDefinition(name, description, content, skill.enabled(), 0L);
        store.saveSkill(normalized);
        log.info("[admin] 已保存自定义技能：name={}，enabled={}", name, skill.enabled());
        return store.findSkill(name).orElse(normalized);
    }

    /**
     * 删除自定义技能。
     *
     * @param name 技能名称
     * @return 是否删除成功
     */
    public boolean deleteSkill(String name) {
        boolean deleted = store.deleteSkill(name);
        if (deleted) {
            log.info("[admin] 已删除自定义技能：name={}", name);
        }
        return deleted;
    }

    /**
     * 把数据库技能定义转换为 SDK 技能对象。
     *
     * @param skill 技能定义
     * @return AgentSkill
     */
    public static AgentSkill toAgentSkill(CustomSkillDefinition skill) {
        return new AgentSkill(
                skill.name(), skill.description(), skill.content(), Map.of(), "database");
    }

    /** 内置工具名称集合，用于自定义工具重名校验。 */
    private Set<String> builtInToolNames() {
        return registryService.builtInToolNames();
    }

    private String requireName(String name, String label) {
        if (name == null || !NAME_PATTERN.matcher(name.trim()).matches()) {
            throw new IllegalArgumentException(
                    label + "不合法：需以小写字母开头，仅含小写字母、数字、下划线或连字符，长度 2-64: " + name);
        }
        return name.trim();
    }

    private String requireText(String value, String label, int maxLength) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + "不能为空");
        }
        String trimmed = value.trim();
        if (trimmed.length() > maxLength) {
            throw new IllegalArgumentException(label + "超长（上限 " + maxLength + " 字符）");
        }
        return trimmed;
    }

    private Map<String, Object> validateParameters(Map<String, Object> parameters) {
        Map<String, Object> schema = parameters == null ? Map.of() : parameters;
        Object type = schema.get("type");
        if (!"object".equals(type)) {
            throw new IllegalArgumentException("入参 Schema 必须是 JSON Schema 对象（type 需为 object）");
        }
        if (!(schema.get("properties") instanceof Map)) {
            throw new IllegalArgumentException("入参 Schema 缺少 properties 对象");
        }
        return new LinkedHashMap<>(schema);
    }

    private String normalizeMethod(String method) {
        String normalized = method == null ? "GET" : method.trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_METHODS.contains(normalized)) {
            throw new IllegalArgumentException("不支持的请求方法: " + method + "（支持 " + ALLOWED_METHODS + "）");
        }
        return normalized;
    }

    private String validateUrl(String urlTemplate) {
        String url = requireText(urlTemplate, "URL 模板", MAX_DESCRIPTION_LENGTH);
        // 占位符可能出现在路径或查询串中，先用占位值替换再做协议校验。
        String probe = url.replaceAll("\\{[^}]*}", "x");
        try {
            URI uri = URI.create(probe);
            String scheme = uri.getScheme();
            if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
                throw new IllegalArgumentException("URL 模板仅支持 http / https 协议: " + urlTemplate);
            }
            if (uri.getHost() == null || uri.getHost().isBlank()) {
                throw new IllegalArgumentException("URL 模板缺少主机名: " + urlTemplate);
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("URL 模板不是合法 URI: " + urlTemplate);
        }
        return url;
    }

    private Map<String, String> validateHeaders(Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) {
            return Map.of();
        }
        Map<String, String> normalized = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if (key == null || key.isBlank() || value == null) {
                throw new IllegalArgumentException("请求头键值不能为空");
            }
            if (key.contains("\r") || key.contains("\n") || value.contains("\r") || value.contains("\n")) {
                throw new IllegalArgumentException("请求头键值不能包含换行符");
            }
            normalized.put(key.trim(), value);
        }
        return Map.copyOf(normalized);
    }

    private int clampTimeout(int timeoutMs) {
        if (timeoutMs <= 0) {
            return 10_000;
        }
        return Math.min(Math.max(timeoutMs, MIN_TIMEOUT_MS), MAX_TIMEOUT_MS);
    }
}
