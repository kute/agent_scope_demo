package org.example.scaffold.chat.worker;

import java.time.Clock;
import java.time.Duration;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.persistence.run.AgentRunStore;
import org.example.scaffold.properties.RunProperties;

/**
 * run 租约管理器：封装租约时长计算、CAS 续租与 fencing 校验。
 *
 * <p>租约规则：
 * <ul>
 *   <li>Worker 领取 run 时写入 {@code lease_owner + lease_until = now + leaseDuration}；</li>
 *   <li>执行期间按 {@code leaseRenewInterval} 调用 {@link #renew}，续租 SQL 同时校验
 *       {@code lease_owner + attempt}（fencing token），任一不匹配返回 {@code false}；</li>
 *   <li>续租失败说明租约已被 Reaper 回收或被新 Worker 接管，调用方必须立即取消本地执行流，
 *       禁止继续写 AgentState 或落终态。</li>
 * </ul>
 */
@Slf4j
public class RunLeaseManager {

    private final AgentRunStore runStore;
    private final RunProperties properties;
    private final Clock clock;

    /**
     * 创建租约管理器。
     *
     * @param runStore   run 存储
     * @param properties run 配置
     */
    public RunLeaseManager(AgentRunStore runStore, RunProperties properties) {
        this(runStore, properties, Clock.systemUTC());
    }

    /**
     * 创建租约管理器（可注入时钟，便于测试）。
     *
     * @param runStore   run 存储
     * @param properties run 配置
     * @param clock      时钟
     */
    public RunLeaseManager(AgentRunStore runStore, RunProperties properties, Clock clock) {
        if (runStore == null) {
            throw new IllegalArgumentException("run 存储不能为空");
        }
        if (properties == null) {
            throw new IllegalArgumentException("run 配置不能为空");
        }
        if (clock == null) {
            throw new IllegalArgumentException("时钟不能为空");
        }
        this.runStore = runStore;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * 计算从当前时间开始的租约过期时间。
     *
     * @param now 当前时间戳（epoch millis）
     * @return 租约过期时间戳
     */
    public long newLeaseUntil(long now) {
        return now + Math.max(1L, properties.getLeaseDuration().toMillis());
    }

    /**
     * 按当前时钟续租。
     *
     * @param runId      run 标识
     * @param leaseOwner Worker 实例标识
     * @param attempt    当前 attempt（fencing token）
     * @return 续租是否成功；{@code false} 表示已失去租约
     */
    public boolean renew(String runId, String leaseOwner, int attempt) {
        return renew(runId, leaseOwner, attempt, clock.millis());
    }

    /**
     * 在指定时间点续租。
     *
     * @param runId      run 标识
     * @param leaseOwner Worker 实例标识
     * @param attempt    当前 attempt（fencing token）
     * @param now        当前时间戳
     * @return 续租是否成功
     */
    public boolean renew(String runId, String leaseOwner, int attempt, long now) {
        long leaseUntil = newLeaseUntil(now);
        boolean renewed = runStore.renewLease(runId, leaseOwner, attempt, leaseUntil, now);
        if (!renewed) {
            log.warn("[lease] 续租失败，租约已失效或被接管：runId={}，leaseOwner={}，attempt={}",
                    runId, leaseOwner, attempt);
        }
        return renewed;
    }

    /** 是否到达续租时间点。 */
    public boolean isRenewDue(long lastRenewAtMillis, long nowMillis) {
        return nowMillis - lastRenewAtMillis >= Math.max(1L, properties.getLeaseRenewInterval().toMillis());
    }

    /** 判断租约在指定时间是否已过期。 */
    public boolean isExpired(Long leaseUntil, long nowMillis) {
        return leaseUntil == null || leaseUntil < nowMillis;
    }

    /** 配置的租约时长。 */
    public Duration leaseDuration() {
        return properties.getLeaseDuration();
    }

    /** 配置的续租间隔。 */
    public Duration renewInterval() {
        return properties.getLeaseRenewInterval();
    }
}
