package org.example.scaffold.controller.chat.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Map;

/**
 * 请求级工具定义请求体。
 *
 * @param name        工具名称（必填）
 * @param description 工具描述
 * @param parameters  JSON Schema 参数定义
 */
public record RequestToolRequest(
        @NotBlank(message = "工具名称不能为空")
        @Size(max = 64, message = "工具名称长度不能超过 64")
        String name,
        @Size(max = 500, message = "工具描述长度不能超过 500")
        String description,
        Map<String, Object> parameters) {
}
