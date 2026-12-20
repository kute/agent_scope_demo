package org.example.scaffold.controller.admin.dto;

/**
 * 管理后台用户权限条目。
 *
 * @param userId         用户标识
 * @param sessionId      会话标识
 * @param mode           权限模式
 * @param permissionData 权限数据 JSON
 * @param updatedAt      更新时间（epoch 毫秒）
 */
public record AdminPermissionItem(
        String userId, String sessionId, String mode, String permissionData, long updatedAt) {
}
