package org.example.scaffold.controller.admin.dto;

/**
 * 管理后台会话条目。
 *
 * @param sessionId    会话标识
 * @param userId       用户标识
 * @param runCount     run 数量
 * @param lastActiveAt 最近活跃时间（epoch 毫秒）
 * @param activeCount  活跃 run 数量
 */
public record AdminSessionItem(
        String sessionId, String userId, long runCount, long lastActiveAt, long activeCount) {
}
