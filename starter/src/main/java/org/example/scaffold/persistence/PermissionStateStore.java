package org.example.scaffold.persistence;

import io.agentscope.core.permission.PermissionContextState;
import java.util.Optional;
import java.util.Set;
import org.example.scaffold.permission.ChatPermissionLevel;

/**
 * 权限状态持久化接口：按 {@code (userId, sessionId)} 保存会话级权限上下文
 * （权限模式 + ALLOW/ASK/DENY 规则 + 工作目录）。
 *
 * <p>权限状态虽然也会作为 {@code AgentState.permissionContext} 的字段随 AgentState 一起落库，
 * 但这里提供独立的表与读写接口，方便直接查询、审计或由管理端单独修改权限配置。
 */
public interface PermissionStateStore {

    /** 读取会话权限状态；不存在时返回空。 */
    Optional<PermissionContextState> find(String userId, String sessionId);

    /** 保存（存在则覆盖）会话权限状态。 */
    void save(String userId, String sessionId, PermissionContextState state);

    /** 会话权限状态是否存在。 */
    boolean exists(String userId, String sessionId);

    /** 删除会话权限状态。 */
    void delete(String userId, String sessionId);

    /** 列出某用户下已持久化权限状态的会话 ID。 */
    Set<String> listSessionIds(String userId);

    /**
     * 读取聊天页显式选择的权限档位；未选择或存储不支持时返回空（由调用方按规则推导）。
     *
     * <p>默认实现返回空：未实现档位持久化的存储仍然可用，只是刷新后档位按规则推导。
     *
     * @param userId    用户标识
     * @param sessionId 会话标识
     * @return 显式档位；没有时返回空
     */
    default Optional<ChatPermissionLevel> findChatLevel(String userId, String sessionId) {
        return Optional.empty();
    }

    /**
     * 保存聊天页显式选择的权限档位。
     *
     * <p>默认实现为空操作：权限规则本身仍会通过 {@link #save} 持久化并生效。
     *
     * @param userId    用户标识
     * @param sessionId 会话标识
     * @param level     目标档位
     */
    default void saveChatLevel(String userId, String sessionId, ChatPermissionLevel level) {
        // 默认不持久化档位：调用方会退化为按规则推导。
    }

    /** 释放资源（默认无操作）。 */
    default void close() {
    }
}
