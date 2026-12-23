package org.example.scaffold.chat.config;

import org.example.scaffold.attachment.AttachmentService;
import org.example.scaffold.chat.event.RunEventLog;
import org.example.scaffold.chat.event.RunEventPublisher;
import org.example.scaffold.chat.memory.InMemoryRunEventLog;
import org.example.scaffold.chat.memory.InMemoryRunQueue;
import org.example.scaffold.chat.queue.RunQueue;
import org.example.scaffold.chat.run.ChatRunService;
import org.example.scaffold.chat.run.StructuredOutputService;
import org.example.scaffold.chat.sse.RunSseService;
import org.example.scaffold.chat.worker.RunLeaseManager;
import org.example.scaffold.chat.worker.RunReaper;
import org.example.scaffold.chat.worker.RunWorker;
import org.example.scaffold.chat.worker.WorkerLifecycle;
import org.example.scaffold.common.ratelimit.RateLimiter;
import org.example.scaffold.observability.RunMetrics;
import org.example.scaffold.persistence.message.ConversationMessageStore;
import org.example.scaffold.persistence.run.AgentRunStore;
import org.example.scaffold.properties.RetentionProperties;
import org.example.scaffold.properties.RunProperties;
import org.example.scaffold.runtime.PendingConfirmationService;
import org.example.scaffold.runtime.PendingExternalExecutionService;
import org.example.scaffold.runtime.contract.AgentRuntime;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * 长任务执行链路装配：Run 服务、Worker 生命周期、Reaper、事件发布器、SSE 服务与内存实现。
 *
 * <p>装配约定：
 * <ul>
 *   <li>Kafka 队列/事件日志实现由 {@code KafkaConfiguration} 按 {@code demo.run.queue/event-log=kafka} 条件注册；</li>
 *   <li>内存队列/事件日志仅在对应配置为 {@code memory} 时注册（仅测试/本地）；</li>
 *   <li>Worker（含 Reaper 与生命周期）仅在 {@code demo.run.role=all|worker} 时注册；
 *       {@code api} 角色只提供 Run API 与 SSE 订阅；</li>
 *   <li>保留清理任务在独立 {@code RetentionConfiguration} 中按开关条件装配。</li>
 * </ul>
 */
@Configuration
@EnableConfigurationProperties({RunProperties.class, RetentionProperties.class})
@Import(RateLimiterConfiguration.class)
public class RunConfiguration {

    /** Run 业务服务：创建 / 幂等 / 取消 / 历史消息分页 / 待确认工具调用查询。 */
    @Bean
    public ChatRunService chatRunService(
            AgentRunStore runStore,
            ConversationMessageStore messageStore,
            RunQueue queue,
            RunEventLog eventLog,
            RunProperties properties,
            RunMetrics runMetrics,
            PlatformTransactionManager transactionManager,
            AttachmentService attachmentService,
            PendingConfirmationService pendingConfirmationService,
            RateLimiter rateLimiter,
            PendingExternalExecutionService pendingExternalExecutionService) {
        return new ChatRunService(
                runStore,
                messageStore,
                queue,
                eventLog,
                properties,
                runMetrics,
                transactionManager,
                java.time.Clock.systemUTC(),
                attachmentService,
                pendingConfirmationService,
                rateLimiter,
                pendingExternalExecutionService);
    }

    /** 结构化输出服务：同步按 JSON Schema 调用模型并返回解析结果。 */
    @Bean
    public StructuredOutputService structuredOutputService(
            AgentRuntime agentRuntime, RunProperties properties, ObjectMapper objectMapper) {
        return new StructuredOutputService(agentRuntime, properties, objectMapper);
    }

    /** 租约管理器：续租与 fencing 校验。 */
    @Bean
    public RunLeaseManager runLeaseManager(AgentRunStore runStore, RunProperties properties) {
        return new RunLeaseManager(runStore, properties);
    }

    /** 事件聚合发布器：合并连续增量后写入事件日志。 */
    @Bean
    public RunEventPublisher runEventPublisher(RunEventLog eventLog, RunProperties properties) {
        return new RunEventPublisher(eventLog, properties);
    }

    /** 内存任务队列（仅 {@code demo.run.queue=memory}）。 */
    @Bean
    @ConditionalOnProperty(prefix = "demo.run", name = "queue", havingValue = "memory")
    public InMemoryRunQueue inMemoryRunQueue(RunProperties properties) {
        return new InMemoryRunQueue(properties.getMemoryQueueCapacity());
    }

    /** 内存事件日志（仅 {@code demo.run.event-log=memory}）。 */
    @Bean
    @ConditionalOnProperty(prefix = "demo.run", name = "event-log", havingValue = "memory")
    public InMemoryRunEventLog inMemoryRunEventLog(RunProperties properties) {
        return new InMemoryRunEventLog(
                properties.getMemoryEventMaxEvents(), properties.getMemoryEventRetention());
    }

    /** Worker 主流程（{@code demo.run.role=all|worker}）。 */
    @Bean
    @ConditionalOnExpression("'${demo.run.role:all}' == 'worker' or '${demo.run.role:all}' == 'all'")
    public RunWorker runWorker(
            AgentRunStore runStore,
            ConversationMessageStore messageStore,
            AgentRuntime agentRuntime,
            RunEventLog eventLog,
            RunEventPublisher eventPublisher,
            RunProperties properties,
            RunMetrics runMetrics,
            RunLeaseManager leaseManager,
            AttachmentService attachmentService) {
        return new RunWorker(
                runStore,
                messageStore,
                agentRuntime,
                eventLog,
                eventPublisher,
                properties,
                runMetrics,
                leaseManager,
                java.time.Clock.systemUTC(),
                RunWorker.defaultWorkerId(),
                attachmentService);
    }

    /** 对账器：回收过期租约并重发滞留 QUEUED run 的命令（{@code demo.run.role=all|worker}）。 */
    @Bean
    @ConditionalOnExpression("'${demo.run.role:all}' == 'worker' or '${demo.run.role:all}' == 'all'")
    public RunReaper runReaper(
            AgentRunStore runStore,
            RunQueue queue,
            RunEventLog eventLog,
            RunProperties properties,
            RunMetrics runMetrics) {
        return new RunReaper(runStore, queue, eventLog, properties, runMetrics);
    }

    /** Worker 生命周期管理：启动消费循环与 Reaper，停机时优雅收敛（{@code demo.run.role=all|worker}）。 */
    @Bean
    @ConditionalOnExpression("'${demo.run.role:all}' == 'worker' or '${demo.run.role:all}' == 'all'")
    public WorkerLifecycle workerLifecycle(
            RunQueue queue,
            RunWorker worker,
            RunReaper reaper,
            RunProperties properties) {
        return new WorkerLifecycle(queue, worker, reaper, properties);
    }

    /** SSE 订阅服务：游标校验、重放与续流、心跳、终态兜底。 */
    @Bean
    public RunSseService runSseService(
            ChatRunService chatRunService, RunEventLog eventLog, RunProperties properties) {
        return new RunSseService(chatRunService, eventLog, properties);
    }
}
