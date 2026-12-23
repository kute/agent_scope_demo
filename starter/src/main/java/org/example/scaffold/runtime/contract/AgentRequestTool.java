package org.example.scaffold.runtime.contract;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 请求级工具定义：随单次请求传入，只对本次运行生效（由 {@code ToolRequestProvider} 转换为
 * 官方 {@code ToolRequestConfig} 并通过 {@code RuntimeContext} 注入 Agent）。
 *
 * @param name        工具名称
 * @param description 工具描述
 * @param parameters  JSON Schema 参数定义（对象类型）
 */
public record AgentRequestTool(
        String name, String description, Map<String, Object> parameters) {

    /** 紧凑构造器：校验名称并规范化描述与参数。 */
    public AgentRequestTool {
        Objects.requireNonNull(name, "工具名称不能为空");
        if (name.isBlank()) {
            throw new IllegalArgumentException("工具名称不能为空");
        }
        description = description == null ? "" : description;
        // JSON Schema 允许 null 值（如 default: null），Map.copyOf 会拒绝 null，
        // 这里保留插入顺序并允许 null 值，避免合法 Schema 在解码/构造时被误判为非法。
        parameters = parameters == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(parameters));
    }
}
