package org.example.scaffold.admin;

import java.util.Map;

/**
 * 管理后台自定义工具定义：一次 HTTP 调用的完整描述。
 *
 * <p>工具在每次创建 Agent 时从数据库读取并注册进本次 run 独占的 Toolkit，因此管理页保存后
 * **下一次 run 即生效**。执行语义固定为「把模型给出的入参按模板拼装成一次 HTTP 请求」，
 * 不执行任何动态代码。
 *
 * @param name        工具名称（snake_case，不得与内置工具重名）
 * @param description 工具描述（展示给模型，决定模型何时调用）
 * @param parameters  入参 JSON Schema（type 必须为 object）
 * @param httpMethod  请求方法：GET / POST / PUT / PATCH / DELETE
 * @param urlTemplate URL 模板，支持 {@code {参数名}} 占位符
 * @param headers     静态请求头
 * @param timeoutMs   请求超时毫秒数
 * @param enabled     是否挂载
 * @param updatedAt   最后更新时间（epoch 毫秒）
 */
public record CustomToolDefinition(
        String name,
        String description,
        Map<String, Object> parameters,
        String httpMethod,
        String urlTemplate,
        Map<String, String> headers,
        int timeoutMs,
        boolean enabled,
        long updatedAt) {
}
