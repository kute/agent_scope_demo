package org.example.scaffold.controller.admin.dto;

import java.util.Map;

/**
 * 管理后台自定义工具保存请求。
 *
 * @param name        工具名称（新增时必填；更新时以路径参数为准）
 * @param description 工具描述
 * @param parameters  入参 JSON Schema（type 必须为 object）
 * @param httpMethod  请求方法：GET / POST / PUT / PATCH / DELETE
 * @param urlTemplate URL 模板，支持 {@code {参数名}} 占位符
 * @param headers     静态请求头
 * @param timeoutMs   超时毫秒数（1s ~ 60s）
 * @param enabled     是否挂载
 */
public record CustomToolRequest(
        String name,
        String description,
        Map<String, Object> parameters,
        String httpMethod,
        String urlTemplate,
        Map<String, String> headers,
        Integer timeoutMs,
        Boolean enabled) {
}
