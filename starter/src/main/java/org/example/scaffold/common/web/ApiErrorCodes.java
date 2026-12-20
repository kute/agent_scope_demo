package org.example.scaffold.common.web;

/**
 * 统一错误响应的业务错误码常量。
 *
 * <p>业务码属于对外契约，新增或改名需同步更新接口文档与测试。
 */
public final class ApiErrorCodes {

    private ApiErrorCodes() {
    }

    /** 参数缺失、格式错误或 Bean Validation 校验失败。 */
    public static final String INVALID_ARGUMENT = "INVALID_ARGUMENT";

    /** run 不存在或不属于当前用户。 */
    public static final String RUN_NOT_FOUND = "RUN_NOT_FOUND";

    /** 同一会话已存在活跃 run。 */
    public static final String RUN_ALREADY_ACTIVE = "RUN_ALREADY_ACTIVE";

    /** 幂等键相同但请求参数不一致。 */
    public static final String IDEMPOTENCY_CONFLICT = "IDEMPOTENCY_CONFLICT";

    /** SSE 断点续流游标格式非法。 */
    public static final String INVALID_EVENT_CURSOR = "INVALID_EVENT_CURSOR";

    /** SSE 断点续流游标对应的事件已超过保留窗口。 */
    public static final String EVENT_CURSOR_EXPIRED = "EVENT_CURSOR_EXPIRED";

    /** 未提供或提供了无效的身份凭据。 */
    public static final String AUTH_REQUIRED = "AUTH_REQUIRED";

    /** 已认证但无权访问目标资源。 */
    public static final String AUTH_FORBIDDEN = "AUTH_FORBIDDEN";

    /** 运行时依赖（如 Kafka）暂不可用。 */
    public static final String RUNTIME_UNAVAILABLE = "RUNTIME_UNAVAILABLE";

    /** 未知服务端错误，不向调用方暴露异常细节。 */
    public static final String INTERNAL_ERROR = "INTERNAL_ERROR";

    /** 通用资源不存在（用于未携带业务码的 404）。 */
    public static final String NOT_FOUND = "NOT_FOUND";

    /** 通用资源状态冲突（用于未携带业务码的 409）。 */
    public static final String CONFLICT = "CONFLICT";

    /** 单用户创建 run 频率超过限流阈值。 */
    public static final String RATE_LIMITED = "RATE_LIMITED";

    /** 单用户活跃 run 数量超过上限。 */
    public static final String ACTIVE_RUN_LIMIT_EXCEEDED = "ACTIVE_RUN_LIMIT_EXCEEDED";
}
