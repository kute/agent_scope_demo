package org.example.scaffold.properties;

import jakarta.validation.constraints.Pattern;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 分布式存储配置，绑定 {@code agentscope.distributed.*}。
 *
 * <p>启用后为 Harness 提供共享工作区 BaseStore、沙箱快照与并发锁；当前示例基于 Redis，
 * 通过 {@code agentscope-extensions-redis} 的 {@code RedisDistributedStore} 构建，
 * 后续可扩展 MySQL / OSS 等实现。
 */
@Data
@Validated
@ConfigurationProperties(prefix = "agentscope.distributed")
public class DistributedStoreProperties {

    /** 是否启用分布式存储；关闭时使用本地工作区与无快照默认行为。 */
    private boolean enabled = false;

    /** 分布式存储类型：当前支持 {@code redis}。 */
    @Pattern(regexp = "redis", message = "agentscope.distributed.type 当前仅支持 redis")
    private String type = "redis";
}
