package org.example.scaffold.component.tools;

import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.tool.ToolBase;
import io.agentscope.core.tool.ToolCallParam;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import reactor.core.publisher.Mono;

/**
 * 外部执行示例工具：调用时让当前 run 暂停并输出待外部执行清单。
 *
 * <p>工具本身不执行任何业务逻辑；调用方需在后续请求的 {@code externalExecutions} 中回填结果，
 * 运行时会把结果封装为 {@code ToolResultBlock} 交给 SDK 恢复执行。
 */
public class ExternalExecutionTool extends ToolBase {

    /** 工具名称。 */
    public static final String NAME = "external_sync";

    /**
     * 创建外部执行示例工具。
     */
    public ExternalExecutionTool() {
        super(ToolBase.builder()
                .name(NAME)
                .description("外部执行示例工具：需要外部系统处理后返回结果；调用会暂停并等待调用方回填执行结果。")
                .inputSchema(inputSchema())
                .readOnly(false)
                .concurrencySafe(false)
                .externalTool(true));
    }

    /** 声明工具参数 Schema：payload 为外部系统需要处理的内容。 */
    private static Map<String, Object> inputSchema() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("payload", Map.of(
                "type", "string",
                "description", "需要外部系统处理的请求内容"));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.of("payload"));
        return schema;
    }

    @Override
    public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
        return Mono.just(ToolResultBlock.suspended(param.getToolUseBlock()));
    }
}
