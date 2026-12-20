package org.example.scaffold.controller.admin.dto;

/**
 * 管理后台权限更新请求。
 *
 * @param userId         用户标识
 * @param sessionId      会话标识
 * @param mode           权限模式
 * @param permissionData 权限数据 JSON
 */
public record AdminPermissionUpdateRequest(
        String userId, String sessionId, String mode, String permissionData) {
}
