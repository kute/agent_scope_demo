package org.example.scaffold.controller.chat.dto;

import java.util.Arrays;
import java.util.List;
import org.example.scaffold.permission.ChatPermissionLevel;

/**
 * 会话权限档位响应：当前档位 + 全部可选档位（供页面渲染选择器）。
 *
 * @param sessionId   会话标识
 * @param level       当前档位传输值（ask / accept_edits / auto / explore / dont_ask / full）
 * @param label       当前档位名称
 * @param description 当前档位说明
 * @param levels      全部可选档位
 */
public record PermissionLevelResponse(
        String sessionId,
        String level,
        String label,
        String description,
        List<PermissionLevelOption> levels) {

    /** 单个可选档位。 */
    public record PermissionLevelOption(String value, String label, String description) {

        static PermissionLevelOption from(ChatPermissionLevel level) {
            return new PermissionLevelOption(level.value(), level.label(), level.description());
        }
    }

    /** 组装响应。 */
    public static PermissionLevelResponse of(String sessionId, ChatPermissionLevel current) {
        return new PermissionLevelResponse(
                sessionId,
                current.value(),
                current.label(),
                current.description(),
                Arrays.stream(ChatPermissionLevel.values())
                        .map(PermissionLevelOption::from)
                        .toList());
    }
}
