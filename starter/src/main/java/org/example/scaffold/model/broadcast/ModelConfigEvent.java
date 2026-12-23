package org.example.scaffold.model.broadcast;

import java.net.InetAddress;
import java.util.UUID;

/**
 * 模型配置变更事件：跨节点广播的最小载荷。
 *
 * <p>只包含事件标识、动作、发生时间与来源节点，不包含 API Key、密文或 Model 对象；
 * 消费方收到事件后应重读数据库最新配置，而不是用事件内容覆盖本地配置。
 *
 * @param eventId     事件唯一标识
 * @param action      变更动作：SAVE / CLEAR / REFRESH
 * @param occurredAt  发生时间毫秒时间戳
 * @param sourceNode  来源节点标识
 */
public record ModelConfigEvent(String eventId, String action, long occurredAt, String sourceNode) {

    /** 生成一条当前节点的配置变更事件。 */
    public static ModelConfigEvent now(String action) {
        return new ModelConfigEvent(UUID.randomUUID().toString(), action, System.currentTimeMillis(), currentNode());
    }

    private static String currentNode() {
        String host = System.getenv("HOSTNAME");
        if (host == null || host.isBlank()) {
            host = System.getenv("COMPUTERNAME");
        }
        if (host != null && !host.isBlank()) {
            return host;
        }
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "node-" + UUID.randomUUID().toString().substring(0, 8);
        }
    }
}
