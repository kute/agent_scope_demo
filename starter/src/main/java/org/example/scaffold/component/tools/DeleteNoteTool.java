package org.example.scaffold.component.tools;

import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionDecision;
import io.agentscope.core.tool.ToolBase;
import io.agentscope.core.tool.ToolCallParam;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import reactor.core.publisher.Mono;

/**
 * 自定义工具（继承 {@link ToolBase} 方式）：删除笔记，并演示“工具内置权限检查”。
 *
 * <p>{@code ToolBase} 适合需要以下能力的场景：
 * <ul>
 *   <li>显式声明 JSON Schema（而不是靠注解反射生成）；</li>
 *   <li>自定义权限策略：重写 {@code checkPermissions(toolInput, context)}；</li>
 *   <li>通过 {@code ToolCallParam} 读取 {@code RuntimeContext} 等上下文。</li>
 * </ul>
 *
 * <p>权限策略：
 * <ul>
 *   <li>路径包含 {@code prod-}（模拟生产资源）→ 直接 DENY；</li>
 *   <li>其余删除请求 → 返回 ASK，交给 HITL 流程让用户确认；</li>
 *   <li>若想交由规则引擎继续判断，可返回 {@code PermissionDecision.passthrough(...)}。</li>
 * </ul>
 */
public class DeleteNoteTool extends ToolBase {

    private final Path notesRoot;

    public DeleteNoteTool(Path notesRoot) {
        super(ToolBase.builder()
                .name("delete_note")
                .description("删除工作区 notes 目录下的指定笔记文件。需要用户确认。")
                .inputSchema(Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "path", Map.of(
                                        "type", "string",
                                        "description", "相对于工作区 notes 目录的文件路径，例如 alice/draft.md")),
                        "required", List.of("path")))
                .readOnly(false)
                .concurrencySafe(false));
        this.notesRoot = notesRoot.toAbsolutePath().normalize();
    }

    /**
     * 工具内置权限检查：优先级高于模式与规则，且 BYPASS 模式也无法绕过。
     *
     * <p>注意 2.0.5 的方法签名：{@code (Map<String,Object> toolInput, PermissionContextState context)}。
     */
    @Override
    public Mono<PermissionDecision> checkPermissions(
            Map<String, Object> toolInput, PermissionContextState context) {
        Object path = toolInput == null ? null : toolInput.get("path");
        if (path instanceof String s && s.contains("prod-")) {
            return Mono.just(PermissionDecision.deny("禁止删除生产资源（路径包含 prod-）: " + s));
        }
        return Mono.just(PermissionDecision.ask("删除笔记是不可逆操作，需要用户确认"));
    }

    /**
     * 工具真正执行逻辑。
     *
     * <p>返回结构化结果 {@link ToolResultBlock}：明确区分 SUCCESS 与 ERROR，
     * 让模型能够可靠判断工具是否失败，而不是靠解析文本前缀猜测。
     */
    @Override
    public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
        String toolCallId = param.getToolUseBlock() == null ? "" : param.getToolUseBlock().getId();
        Object rawPath = param.getInput() == null ? null : param.getInput().get("path");
        if (!(rawPath instanceof String rel) || rel.isBlank()) {
            return Mono.just(errorBlock(toolCallId, "缺少参数 path"));
        }

        Path target = notesRoot.resolve(rel).normalize();
        // 防止路径穿越：目标必须仍位于 notesRoot 之内。
        if (!target.startsWith(notesRoot)) {
            return Mono.just(errorBlock(toolCallId, "非法路径，拒绝访问: " + rel));
        }
        try {
            boolean deleted = Files.deleteIfExists(target);
            String text = deleted
                    ? "已删除笔记: notes/" + notesRoot.relativize(target)
                    : "笔记不存在: notes/" + notesRoot.relativize(target);
            return Mono.just(ToolResultBlock.builder()
                    .id(toolCallId)
                    .name(getName())
                    .state(ToolResultState.SUCCESS)
                    .output(TextBlock.builder().text(text).build())
                    .build());
        } catch (IOException e) {
            return Mono.just(errorBlock(toolCallId, "删除失败: " + e.getMessage()));
        }
    }

    private ToolResultBlock errorBlock(String toolCallId, String message) {
        return ToolResultBlock.builder()
                .id(toolCallId)
                .name(getName())
                .state(ToolResultState.ERROR)
                .output(TextBlock.builder().text(message).build())
                .build();
    }
}
