package org.example.scaffold.chat.session;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.common.exception.ApiException;
import org.example.scaffold.common.web.ApiErrorCodes;
import org.example.scaffold.persistence.run.AgentRunRecord;
import org.example.scaffold.persistence.run.AgentRunStore;
import org.example.scaffold.persistence.session.ChatSessionRecord;
import org.example.scaffold.persistence.session.ChatSessionStore;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 会话业务服务：会话列表、新建会话标识与删除会话。
 *
 * <p>约定：
 * <ul>
 *   <li>会话没有独立表，由 {@code agent_run.session_id} 隐式构成：新建会话只分配标识，
 *       会话在首次创建 run 时落库，因此空会话不会出现在列表中；</li>
 *   <li>列表标题取会话内最早一条用户消息（单行截断），不返回消息正文；</li>
 *   <li>所有操作都校验归属：不属于当前用户的会话统一按不存在（404）处理，避免资源枚举；</li>
 *   <li>删除要求会话内没有活跃 run（QUEUED / RUNNING），否则返回 {@code 409 RUN_ALREADY_ACTIVE}；</li>
 *   <li>日志只输出 sessionId / userId 等低敏标识，不输出用户输入与模型输出正文。</li>
 * </ul>
 */
@Slf4j
public class ChatSessionService {

    /** 单页最大条数。 */
    public static final int MAX_LIMIT = 100;

    /** 会话/用户标识长度上限（与 schema VARCHAR(191) 对齐）。 */
    private static final int MAX_KEY_LENGTH = 191;

    /** 标题最大字符数，超出部分截断。 */
    private static final int TITLE_MAX_CHARS = 60;

    private final ChatSessionStore sessionStore;
    private final AgentRunStore runStore;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;

    /**
     * 创建会话服务（系统时钟）。
     *
     * @param sessionStore      会话存储
     * @param runStore          run 存储（归属校验与活跃 run 判断）
     * @param transactionManager 事务管理器
     */
    public ChatSessionService(
            ChatSessionStore sessionStore,
            AgentRunStore runStore,
            PlatformTransactionManager transactionManager) {
        this(sessionStore, runStore, transactionManager, Clock.systemUTC());
    }

    /**
     * 创建会话服务（可注入时钟，便于测试）。
     *
     * @param sessionStore      会话存储
     * @param runStore          run 存储
     * @param transactionManager 事务管理器
     * @param clock             时钟
     */
    public ChatSessionService(
            ChatSessionStore sessionStore,
            AgentRunStore runStore,
            PlatformTransactionManager transactionManager,
            Clock clock) {
        if (sessionStore == null
                || runStore == null
                || transactionManager == null
                || clock == null) {
            throw new IllegalArgumentException("ChatSessionService 依赖不能为空");
        }
        this.sessionStore = sessionStore;
        this.runStore = runStore;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    /**
     * 分页列出会话（按最近活跃时间倒序）。
     *
     * @param userId 当前用户标识
     * @param limit  单页条数（1..100）
     * @param offset 偏移量（≥0）
     * @return 会话分页结果
     */
    public SessionPage list(String userId, int limit, long offset) {
        String owner = requireKey(userId, "userId");
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new IllegalArgumentException("limit 必须在 1.." + MAX_LIMIT + " 之间");
        }
        if (offset < 0) {
            throw new IllegalArgumentException("offset 不能为负数");
        }
        // 多取一条判断是否还有更早的会话，避免额外 count 查询。
        List<ChatSessionRecord> rows = sessionStore.listByUser(owner, limit + 1, offset);
        boolean hasMore = rows.size() > limit;
        List<ChatSessionRecord> page = hasMore
                ? new ArrayList<>(rows.subList(0, limit))
                : new ArrayList<>(rows);
        List<ChatSessionSummary> items = page.stream()
                .map(row -> new ChatSessionSummary(
                        row.sessionId(),
                        normalizeTitle(row.title()),
                        row.lastActiveAt(),
                        row.activeRunId(),
                        row.activeRunId() != null))
                .toList();
        return new SessionPage(List.copyOf(items), hasMore);
    }

    /**
     * 分配一个新的会话标识（不落库，会话在首次创建 run 时产生）。
     *
     * @param userId 当前用户标识
     * @return 新会话标识与创建时间
     */
    public CreatedSession create(String userId) {
        String owner = requireKey(userId, "userId");
        String sessionId = UUID.randomUUID().toString();
        long now = clock.millis();
        log.info("[session] 已分配新会话标识：sessionId={}，userId={}", sessionId, owner);
        return new CreatedSession(sessionId, now);
    }

    /**
     * 删除会话：清理该会话下归属当前用户的消息与终态 run。
     *
     * @param userId    当前用户标识
     * @param sessionId 会话标识
     * @throws ApiException 会话不存在或非本人时 404；会话仍有活跃 run 时 409
     */
    public void delete(String userId, String sessionId) {
        String owner = requireKey(userId, "userId");
        String session = requireKey(sessionId, "sessionId");
        if (!runStore.existsBySessionAndUser(session, owner)) {
            throw new ApiException(
                    ApiErrorCodes.NOT_FOUND, HttpStatus.NOT_FOUND, "会话不存在或无权访问");
        }
        Optional<AgentRunRecord> active = runStore.findActiveBySession(session);
        if (active.isPresent()) {
            throw new ApiException(
                    ApiErrorCodes.RUN_ALREADY_ACTIVE,
                    HttpStatus.CONFLICT,
                    "会话仍有运行中的任务，请先取消后再删除",
                    Map.of("activeRunId", active.get().runId()));
        }
        transactionTemplate.executeWithoutResult(status ->
                sessionStore.deleteBySessionAndUser(session, owner));
        log.info("[session] 已删除会话：sessionId={}，userId={}", session, owner);
    }

    /** 标题规范化：折叠空白与换行为单行，并截断到 {@link #TITLE_MAX_CHARS} 个字符。 */
    private static String normalizeTitle(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String singleLine = raw.replaceAll("\\s+", " ").trim();
        if (singleLine.isEmpty()) {
            return null;
        }
        return singleLine.length() <= TITLE_MAX_CHARS
                ? singleLine
                : singleLine.substring(0, TITLE_MAX_CHARS) + "…";
    }

    /** 校验并规范化用户/会话标识。 */
    private static String requireKey(String raw, String name) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException(name + " 不能为空");
        }
        String value = raw.trim();
        if (value.length() > MAX_KEY_LENGTH) {
            throw new IllegalArgumentException(name + " 长度不能超过 " + MAX_KEY_LENGTH);
        }
        return value;
    }

    /**
     * 会话分页结果。
     *
     * @param items   当前页会话
     * @param hasMore 是否还有更早的会话
     */
    public record SessionPage(List<ChatSessionSummary> items, boolean hasMore) {
    }

    /**
     * 会话摘要。
     *
     * @param sessionId    会话标识
     * @param title        标题（最早一条用户消息，单行截断），无用户消息时为空
     * @param lastActiveAt 最近活跃时间（epoch millis）
     * @param activeRunId  当前活跃 run 标识，无活跃 run 时为空
     * @param running      是否有活跃 run
     */
    public record ChatSessionSummary(
            String sessionId,
            String title,
            long lastActiveAt,
            String activeRunId,
            boolean running) {
    }

    /**
     * 新建会话结果。
     *
     * @param sessionId 会话标识
     * @param createdAt 创建时间（epoch millis）
     */
    public record CreatedSession(String sessionId, long createdAt) {
    }
}
