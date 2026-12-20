package org.example.scaffold.chat.session;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.persistence.message.ConversationMessageStore;
import org.example.scaffold.persistence.run.AgentRunStore;
import org.example.scaffold.properties.RetentionProperties;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * 会话数据保留清理服务：按配置的保留天数分批删除过期消息与终态 run 记录。
 *
 * <p>清理规则：
 * <ul>
 *   <li>仅在 {@code demo.retention.enabled=true} 时由 Spring 注册并调度；关闭时 {@link #cleanup()} 直接返回；</li>
 *   <li>消息按 {@code created_at < now - messageDays} 分批删除；</li>
 *   <li>run 仅删除已终态且 {@code finished_at < now - runDays} 的记录，绝不删除 QUEUED / RUNNING；</li>
 *   <li>每批最多 {@code batchSize} 条，循环直到某批不足批量；日志只记录清理数量，不输出正文或标识。</li>
 * </ul>
 */
@Slf4j
public class SessionRetentionService {

    private final ConversationMessageStore messageStore;
    private final AgentRunStore runStore;
    private final RetentionProperties properties;
    private final Clock clock;

    /**
     * 创建保留清理服务（系统时钟）。
     *
     * @param messageStore 会话消息存储
     * @param runStore     run 存储
     * @param properties   保留配置
     */
    public SessionRetentionService(
            ConversationMessageStore messageStore,
            AgentRunStore runStore,
            RetentionProperties properties) {
        this(messageStore, runStore, properties, Clock.systemUTC());
    }

    /**
     * 创建保留清理服务（可注入时钟，便于测试）。
     *
     * @param messageStore 会话消息存储
     * @param runStore     run 存储
     * @param properties   保留配置
     * @param clock        时钟
     */
    public SessionRetentionService(
            ConversationMessageStore messageStore,
            AgentRunStore runStore,
            RetentionProperties properties,
            Clock clock) {
        if (messageStore == null || runStore == null || properties == null || clock == null) {
            throw new IllegalArgumentException("SessionRetentionService 依赖不能为空");
        }
        this.messageStore = messageStore;
        this.runStore = runStore;
        this.properties = properties;
        this.clock = clock;
    }

    /** 定时清理入口（cron 来自 {@code demo.retention.cron}）。 */
    @Scheduled(cron = "${demo.retention.cron:0 30 3 * * *}")
    public void scheduledCleanup() {
        try {
            cleanup();
        } catch (RuntimeException e) {
            log.error("[retention] 定时清理失败：error={}", e.getClass().getSimpleName(), e);
        }
    }

    /**
     * 执行一轮清理：分别分批删除过期消息与过期终态 run。
     *
     * @return 清理结果（消息与 run 删除数量）
     */
    public CleanupResult cleanup() {
        if (!properties.isEnabled()) {
            log.debug("[retention] 保留清理已关闭，跳过执行");
            return new CleanupResult(0, 0);
        }
        int batchSize = Math.max(1, properties.getBatchSize());
        long now = clock.millis();
        long messageCutoff = now - Duration.ofDays(Math.max(1, properties.getMessageDays())).toMillis();
        long runCutoff = now - Duration.ofDays(Math.max(1, properties.getRunDays())).toMillis();
        int deletedMessages = deleteMessagesInBatches(messageCutoff, batchSize);
        int deletedRuns = deleteRunsInBatches(runCutoff, batchSize);
        log.info("[retention] 清理完成：deletedMessages={}，deletedRuns={}，messageDays={}，runDays={}",
                deletedMessages, deletedRuns, properties.getMessageDays(), properties.getRunDays());
        return new CleanupResult(deletedMessages, deletedRuns);
    }

    private int deleteMessagesInBatches(long cutoff, int batchSize) {
        int total = 0;
        while (true) {
            int deleted = messageStore.deleteOlderThan(cutoff, batchSize);
            total += deleted;
            if (deleted < batchSize) {
                return total;
            }
        }
    }

    private int deleteRunsInBatches(long cutoff, int batchSize) {
        int total = 0;
        while (true) {
            int deleted = runStore.deleteTerminalOlderThan(cutoff, batchSize);
            total += deleted;
            if (deleted < batchSize) {
                return total;
            }
        }
    }

    /** 清理结果：删除的消息数与 run 数。 */
    public record CleanupResult(int deletedMessages, int deletedRuns) {
    }
}
