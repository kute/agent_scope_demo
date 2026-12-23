package org.example.scaffold.properties;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import java.time.Duration;
import lombok.Data;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 脚手架 Redis 配置，绑定 {@code agentscope.redis.*}。
 *
 * <p>Redis 用于限流、会话状态存储与分布式工作区/沙箱协调；默认关闭，开启后启动阶段执行
 * {@code PING} 校验，不可用时快速失败。URI 可能包含密码，禁止输出到日志。
 */
@Data
@Validated
@ConfigurationProperties(prefix = "agentscope.redis")
public class ScaffoldRedisProperties {

    /** 是否启用 Redis；关闭时所有 Redis 相关能力保持内存或 JDBC 实现。 */
    private boolean enabled = false;

    /** Redis 连接 URI，例如 {@code redis://localhost:6379}；敏感字段，不参与 toString。 */
    @ToString.Exclude
    @NotBlank
    private String uri = "redis://localhost:6379";

    /** 键前缀；会话状态默认在其后追加 {@code session:}，分布式存储直接使用该前缀。 */
    @NotBlank
    private String keyPrefix = "agentscope:";

    /** Redis Cluster 场景建议使用 V1（会话段加 hash tag），单机默认 V0。 */
    @Pattern(regexp = "V0|V1", message = "agentscope.redis.key-layout-version 仅支持 V0 / V1")
    private String keyLayoutVersion = "V0";

    /** 连接与命令超时。 */
    private Duration connectTimeout = Duration.ofSeconds(3);

    /** Redis 不可用时是否启动失败；默认 true，避免运行期才发现配置错误。 */
    private boolean failFast = true;
}
