package org.example.scaffold.persistence.run;

import java.util.List;
import java.util.Optional;

/**
 * run 持久化接口：封装 {@code agent_run} 表的创建、查询、CAS 状态流转与租约操作。
 *
 * <p>实现约定：
 * <ul>
 *   <li>所有状态更新使用单条 SQL CAS（{@code UPDATE ... WHERE run_id=? AND status=? [AND lease_owner=? AND attempt=?]}），
 *       返回受影响行数是否为 1；返回 {@code false} 表示竞争失败，调用方必须中止本地执行或进入重试判断；</li>
 *   <li>{@code (user_id, idempotency_key)} 与 {@code (session_id, active_key)} 唯一约束由数据库兜底，
 *       插入冲突时抛出数据访问异常；</li>
 *   <li>终态写入必须清理 {@code active_key} 与租约字段。</li>
 * </ul>
 */
public interface AgentRunStore {

    /**
     * 插入新 run；活跃态自动写入 {@code active_key='ACTIVE'}，终态写入 {@code NULL}。
     *
     * @param run 待插入记录
     * @throws org.springframework.dao.DataAccessException 唯一约束冲突或数据库错误
     */
    void insert(AgentRunRecord run);

    /**
     * 按主键查询。
     *
     * @param runId 运行标识
     * @return 记录，不存在时为空
     */
    Optional<AgentRunRecord> findById(String runId);

    /**
     * 按幂等键查询（同一用户范围）。
     *
     * @param userId         用户标识
     * @param idempotencyKey 幂等键
     * @return 记录，不存在时为空
     */
    Optional<AgentRunRecord> findByIdempotencyKey(String userId, String idempotencyKey);

    /**
     * 查询会话当前的活跃 run（{@code active_key='ACTIVE'}）。
     *
     * @param sessionId 会话标识
     * @return 活跃 run，不存在时为空
     */
    Optional<AgentRunRecord> findActiveBySession(String sessionId);

    /**
     * 列出用户当前全部活跃 run，用于单用户活跃上限判断。
     *
     * @param userId 用户标识
     * @return 活跃 run 列表，按创建时间升序
     */
    List<AgentRunRecord> findActiveByUser(String userId);

    /**
     * CAS：{@code QUEUED -> RUNNING}，{@code attempt + 1} 并写入租约与首次开始时间。
     *
     * @param runId      run 标识
     * @param leaseOwner Worker 实例标识
     * @param leaseUntil 租约过期时间
     * @param now        当前时间
     * @return 是否成功领取
     */
    boolean markRunning(String runId, String leaseOwner, long leaseUntil, long now);

    /**
     * CAS：续租（校验 {@code lease_owner + attempt}）。
     *
     * @param runId      run 标识
     * @param leaseOwner 租约持有者
     * @param attempt    当前尝试次数（fencing token）
     * @param leaseUntil 新租约过期时间
     * @param now        当前时间
     * @return 续租是否成功；返回 {@code false} 时必须立即中止本地执行
     */
    boolean renewLease(String runId, String leaseOwner, int attempt, long leaseUntil, long now);

    /**
     * CAS：为 RUNNING run 写入 {@code cancel_requested=1}（重复请求幂等）。
     *
     * @param runId run 标识
     * @param now   当前时间
     * @return 是否命中 RUNNING 状态
     */
    boolean requestCancel(String runId, long now);

    /**
     * CAS：{@code QUEUED -> CANCELLED}，清理活跃标记并写终态时间。
     *
     * @param runId run 标识
     * @param now   终态时间
     * @return 是否成功取消排队中的 run
     */
    boolean cancelQueued(String runId, long now);

    /**
     * CAS：{@code RUNNING -> COMPLETED}，需同时匹配租约与 attempt，且未被请求取消。
     *
     * @param runId           run 标识
     * @param leaseOwner      租约持有者
     * @param attempt         当前 attempt
     * @param outputMessageId 助手输出消息标识
     * @param usageJson       用量 JSON，可为空
     * @param now             终态时间
     * @return 是否成功完成
     */
    boolean complete(
            String runId,
            String leaseOwner,
            int attempt,
            String outputMessageId,
            String usageJson,
            long now);

    /**
     * CAS：{@code RUNNING -> FAILED}，需匹配租约与 attempt；保存已产生的部分输出与用量。
     *
     * @param runId           run 标识
     * @param leaseOwner      租约持有者
     * @param attempt         当前 attempt
     * @param errorCode       失败错误码
     * @param errorMessage    安全错误文案
     * @param outputMessageId 部分输出消息标识，可为空
     * @param usageJson       用量 JSON，可为空
     * @param now             终态时间
     * @return 是否成功标记失败
     */
    boolean fail(
            String runId,
            String leaseOwner,
            int attempt,
            String errorCode,
            String errorMessage,
            String outputMessageId,
            String usageJson,
            long now);

    /**
     * CAS：{@code QUEUED -> FAILED}，用于入队失败等未开始执行的失败。
     *
     * @param runId        run 标识
     * @param errorCode    失败错误码
     * @param errorMessage 安全错误文案
     * @param now          终态时间
     * @return 是否成功标记失败
     */
    boolean failQueued(String runId, String errorCode, String errorMessage, long now);

    /**
     * CAS：{@code RUNNING -> CANCELLED}，需匹配租约与 attempt；保存已产生的部分输出与用量。
     *
     * @param runId           run 标识
     * @param leaseOwner      租约持有者
     * @param attempt         当前 attempt
     * @param outputMessageId 部分输出消息标识，可为空
     * @param usageJson       用量 JSON，可为空
     * @param now             终态时间
     * @return 是否成功取消执行中的 run
     */
    boolean cancelRunning(
            String runId,
            String leaseOwner,
            int attempt,
            String outputMessageId,
            String usageJson,
            long now);

    /**
     * CAS：租约已过期的 {@code RUNNING -> QUEUED}，保留活跃标记与 attempt，清理租约字段。
     *
     * @param runId      run 标识
     * @param leaseOwner 原租约持有者
     * @param attempt    原 attempt
     * @param now        当前时间
     * @return 是否成功重新入队
     */
    boolean requeueExpired(String runId, String leaseOwner, int attempt, long now);

    /**
     * CAS：租约已过期且达到最大尝试次数的 {@code RUNNING -> FAILED}。
     *
     * @param runId        run 标识
     * @param leaseOwner   原租约持有者
     * @param attempt      原 attempt
     * @param errorCode    失败错误码（如 {@code LEASE_EXPIRED_MAX_ATTEMPTS}）
     * @param errorMessage 安全错误文案
     * @param now          终态时间
     * @return 是否成功标记失败
     */
    boolean failExpired(
            String runId,
            String leaseOwner,
            int attempt,
            String errorCode,
            String errorMessage,
            long now);

    /**
     * CAS：主动释放租约并将 {@code RUNNING -> QUEUED}，用于优雅下线时交还未完成的任务。
     *
     * @param runId      run 标识
     * @param leaseOwner 当前租约持有者
     * @param attempt    当前 attempt（fencing token）
     * @param now        当前时间
     * @return 是否成功释放
     */
    boolean releaseLease(String runId, String leaseOwner, int attempt, long now);

    /**
     * 分批删除超过保留窗口的终态 run（不会删除 QUEUED / RUNNING）。
     *
     * @param cutoff    终态时间截止时间戳（epoch millis，仅删除 {@code finished_at < cutoff}）
     * @param batchSize 单批最大删除条数（必须大于 0）
     * @return 本批实际删除条数
     */
    int deleteTerminalOlderThan(long cutoff, int batchSize);

    /**
     * 查询最老 QUEUED run 的创建时间，用于排队年龄指标。
     *
     * @return 创建时间戳；无 QUEUED run 时返回 {@code null}
     */
    Long findOldestQueuedCreatedAt();

    /**
     * 查询租约已过期的 RUNNING run，供 Reaper 对账回收。
     *
     * @param now   当前时间
     * @param limit 最大返回条数
     * @return 按租约过期时间升序的记录
     */
    List<AgentRunRecord> findExpiredRunning(long now, int limit);

    /**
     * 查询滞留超过阈值的 QUEUED run（覆盖 DB 提交后、produce 前崩溃的窗口）。
     *
     * @param queuedBefore updated_at 截止时间（毫秒时间戳）
     * @param limit        最大返回条数
     * @return 按创建时间升序的记录
     */
    List<AgentRunRecord> findStaleQueued(long queuedBefore, int limit);

    /**
     * 刷新 QUEUED run 的 {@code updated_at}，用于 Reaper 重发命令时做节流（同一次滞留只重发一次）。
     *
     * @param runId run 标识
     * @param now   当前时间
     * @return 是否命中 QUEUED 状态并完成刷新
     */
    boolean touchQueued(String runId, long now);

    /**
     * 判断会话是否属于指定用户（存在至少一条归属于该用户的 run）。
     *
     * <p>用于历史消息等按会话访问的接口做归属校验，避免泄露其他用户的会话是否存在。
     *
     * @param sessionId 会话标识
     * @param userId    用户标识
     * @return 存在归属关系返回 {@code true}
     */
    boolean existsBySessionAndUser(String sessionId, String userId);
}
