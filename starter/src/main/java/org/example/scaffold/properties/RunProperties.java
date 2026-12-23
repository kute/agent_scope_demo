package org.example.scaffold.properties;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.time.Duration;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 异步 run 执行配置，绑定 {@code demo.run.*}。
 *
 * <p>包含执行角色、队列/事件日志实现选择、Kafka 主题与保留策略、Worker 租约/重试/优雅下线、
 * SSE 心跳与终态兜底、输入上限与并发限流等配置。所有字段都有安全默认值，生产环境敏感配置
 * （Kafka 认证等）只通过 {@code spring.kafka.*} 与 {@code application-local.yml}/环境变量注入。
 */
@Data
@Validated
@ConfigurationProperties(prefix = "demo.run")
public class RunProperties {

    /** 运行角色：{@code all}（API + Worker）/ {@code api} / {@code worker}。 */
    @NotBlank
    @Pattern(regexp = "all|api|worker", message = "demo.run.role 仅支持 all / api / worker")
    private String role = "all";

    /** 命令队列实现：{@code kafka}（默认）或 {@code memory}（仅本地/测试）。 */
    @NotBlank
    @Pattern(regexp = "kafka|memory", message = "demo.run.queue 仅支持 kafka / memory")
    private String queue = "kafka";

    /** 事件日志实现：{@code kafka}（默认）或 {@code memory}（仅本地/测试）。 */
    @NotBlank
    @Pattern(regexp = "kafka|memory", message = "demo.run.event-log 仅支持 kafka / memory")
    private String eventLog = "kafka";

    /** 未启用鉴权时的本地默认用户标识；启用鉴权后以 {@code RequestIdentity.userId} 为准。 */
    @NotBlank
    private String defaultUserId = "local-user";

    /** 单用户最大活跃 run 数。 */
    @Min(1)
    private int maxActivePerUser = 2;

    /** 单用户每分钟创建 run 上限。 */
    @Min(1)
    private int createRateLimitPerMinute = 30;

    /** 创建限流后端：{@code memory}（默认，进程内滑动窗口）或 {@code redis}（跨节点原子限流）。 */
    @NotBlank
    @Pattern(regexp = "memory|redis", message = "demo.run.rate-limit-backend 仅支持 memory / redis")
    private String rateLimitBackend = "memory";

    /** 单次输入字符上限。 */
    @Min(1)
    private int maxInputChars = 8000;

    /** run 最大尝试次数（含首次执行）。 */
    @Min(1)
    private int maxAttempts = 3;

    /** run 级执行超时。 */
    @NotNull
    private Duration runTimeout = Duration.ofMinutes(30);

    /** Worker 租约时长。 */
    @NotNull
    private Duration leaseDuration = Duration.ofSeconds(60);

    /** Worker 租约续租间隔。 */
    @NotNull
    private Duration leaseRenewInterval = Duration.ofSeconds(15);

    /** Reaper 扫描周期。 */
    @NotNull
    private Duration reaperInterval = Duration.ofSeconds(15);

    /** {@code QUEUED} 滞留超过该阈值后重发命令。 */
    @NotNull
    private Duration queuedStaleThreshold = Duration.ofSeconds(30);

    /** Worker 优雅下线等待进行中任务完成的最长时间。 */
    @NotNull
    private Duration shutdownGrace = Duration.ofSeconds(20);

    /** SSE 心跳间隔；0 表示关闭。 */
    @NotNull
    private Duration sseHeartbeat = Duration.ofSeconds(15);

    /** SSE 空闲时检查数据库终态兜底的间隔；0 表示关闭。 */
    @NotNull
    private Duration sseIdleDbCheck = Duration.ofSeconds(5);

    /** 增量事件聚合时间窗口。 */
    @NotNull
    private Duration eventCoalesceWindow = Duration.ofMillis(80);

    /** 增量事件聚合字符阈值，达到即发送。 */
    @Min(1)
    private int eventCoalesceMaxChars = 512;

    /** 内存队列容量（仅 {@code queue=memory} 生效）。 */
    @Min(1)
    private int memoryQueueCapacity = 1000;

    /** 内存事件日志最大事件数（仅 {@code event-log=memory} 生效）。 */
    @Min(1)
    private int memoryEventMaxEvents = 10000;

    /** 内存事件日志保留窗口（仅 {@code event-log=memory} 生效）。 */
    @NotNull
    private Duration memoryEventRetention = Duration.ofHours(2);

    /** Kafka 相关配置。 */
    @Valid
    @NotNull
    private Kafka kafka = new Kafka();

    /**
     * Kafka 主题、副本、保留时间与消费者参数。
     */
    @Data
    @Validated
    public static class Kafka {

        /** 任务命令主题。 */
        @NotBlank
        private String commandsTopic = "agent.runs.commands";

        /** 每 run 事件日志主题。 */
        @NotBlank
        private String eventsTopic = "agent.runs.events";

        /** 非法命令死信主题。 */
        @NotBlank
        private String dltTopic = "agent.runs.commands.dlt";

        /** 命令消费组。 */
        @NotBlank
        private String consumerGroupId = "agent-run-worker";

        /** 新建 Topic 时的分区数。 */
        @Min(1)
        private int topicPartitions = 6;

        /** 新建 Topic 时的副本数；本地 Compose 为 1，生产必须 ≥ 3。 */
        @Min(1)
        private int topicReplicas = 1;

        /** 命令主题保留时间。 */
        @NotNull
        private Duration commandsRetention = Duration.ofDays(7);

        /** 事件主题保留时间，需大于典型 run 时长。 */
        @NotNull
        private Duration eventsRetention = Duration.ofHours(2);

        /** 死信主题保留时间。 */
        @NotNull
        private Duration dltRetention = Duration.ofDays(14);

        /** Kafka 生产等待元数据超时时间。 */
        @NotNull
        private Duration produceTimeout = Duration.ofSeconds(10);

        /** 每个 Worker 的消费并发数（消费者线程数）。 */
        @Min(1)
        private int consumerConcurrency = 2;

        /** 单 Worker 单次拉取命令数。 */
        @Min(1)
        private int maxPollRecords = 1;

        /** 是否自动创建 Topic（仅本地/开发；生产关闭）。 */
        private boolean autoCreateTopics = true;

        /** 自动创建时文件清理策略是否启用。 */
        private boolean topicCleanupPolicyCompactDelete = false;
    }
}
