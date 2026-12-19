package org.example.scaffold.persistence;

import io.agentscope.core.permission.PermissionContextState;
import java.util.Optional;
import java.util.Set;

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

    /** 释放资源（默认无操作）。 */
    default void close() {
    }
}
