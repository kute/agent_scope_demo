package org.example.scaffold.permission;

import io.agentscope.core.permission.AdditionalWorkingDirectory;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionMode;
import io.agentscope.core.permission.PermissionRule;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.persistence.PermissionStateStore;

/**
 * 会话级权限档位服务：读取与切换聊天页的 6 档权限（默认询问 / 自动编辑 / 无需询问 / 只读探索 / 无人值守 / 完全访问）。
 *
 * <p>为什么需要重写规则而不仅是切换模式：AgentScope 的判定顺序是
 * <b>DENY 规则 → ASK 规则 → 工具内置检查 → ALLOW 规则 → BYPASS 兜底 → 默认 ASK</b>，
 * 显式 ASK 规则优先于模式。因此「无需询问 / 完全访问」必须把会话的 ASK 规则移除，
 * 否则 {@code execute} 这类显式 ASK 的工具在任何模式下都会继续暂停。
 *
 * <p>重写策略（保留已有 ALLOW 规则与工作目录，避免丢失 HITL 追加的放行规则）：
 * <ul>
 *   <li>{@link ChatPermissionLevel#ASK}：模式 {@code DEFAULT}；ASK / DENY 规则取「会话现有 ∪ 权限模板」，
 *       因此从其他档位切回时模板里的 ASK / DENY 规则会被恢复；</li>
 *   <li>{@link ChatPermissionLevel#AUTO}：模式 {@code BYPASS}；清空 ASK 规则，DENY 规则取「会话现有 ∪ 模板」；</li>
 *   <li>{@link ChatPermissionLevel#FULL}：模式 {@code BYPASS}；清空 ASK 与 DENY 规则；</li>
 *   <li>{@link ChatPermissionLevel#ACCEPT_EDITS}：模式 {@code ACCEPT_EDITS}；保留 ASK / DENY 规则；</li>
 *   <li>{@link ChatPermissionLevel#EXPLORE}：模式 {@code EXPLORE}；清空 ASK 规则、保留 DENY 规则；</li>
 *   <li>{@link ChatPermissionLevel#DONT_ASK}：模式 {@code DONT_ASK}；清空 ASK 规则、保留 DENY 规则。</li>
 * </ul>
 *
 * <p>档位本身持久化在权限表的 {@code chat_level} 列（见 {@link PermissionStateStore}）；
 * 该列缺失时降级为按规则推导，不影响权限规则本身的生效。
 *
 * <p>注意：切换档位<b>不会</b>处理会话里已经处于待确认（ASKING）状态的工具调用——
 * 那些调用仍需用户显式允许或拒绝，避免隐式执行命令。
 */
@Slf4j
public class SessionPermissionService {

    private final PermissionStateStore permissionStore;
    /** 新会话的默认权限模板（演示层提供）；为空表示无模板规则。 */
    private final PermissionContextState template;

    /**
     * 创建权限档位服务。
     *
     * @param permissionStore 会话权限状态存储
     * @param template        默认权限模板，可为空
     */
    public SessionPermissionService(PermissionStateStore permissionStore, PermissionContextState template) {
        if (permissionStore == null) {
            throw new IllegalArgumentException("permissionStore 不能为空");
        }
        this.permissionStore = permissionStore;
        this.template = template;
    }

    /**
     * 读取会话当前权限档位。
     *
     * <p>优先使用显式持久化的档位；没有时按权限规则推导（会话尚无权限记录时按模板推导）。
     *
     * @param userId    用户标识
     * @param sessionId 会话标识
     * @return 当前档位；无法判定时返回 {@link ChatPermissionLevel#ASK}
     */
    public ChatPermissionLevel current(String userId, String sessionId) {
        requireSession(sessionId);
        Optional<ChatPermissionLevel> explicit = permissionStore.findChatLevel(userId, sessionId);
        if (explicit.isPresent()) {
            return explicit.get();
        }
        return derive(permissionStore.find(userId, sessionId).orElse(template));
    }

    /**
     * 切换会话权限档位：重写权限规则并持久化档位。
     *
     * <p>下一次 run 生效（Agent 每次 run 都会从权限表重新加载权限上下文）。
     *
     * @param userId    用户标识
     * @param sessionId 会话标识
     * @param level     目标档位
     * @return 切换后的档位
     */
    public ChatPermissionLevel update(String userId, String sessionId, ChatPermissionLevel level) {
        requireSession(sessionId);
        if (level == null) {
            throw new IllegalArgumentException("权限档位不能为空");
        }
        PermissionContextState base = permissionStore.find(userId, sessionId).orElse(template);
        PermissionContextState next = rewrite(base, template, level);
        permissionStore.save(userId, sessionId, next);
        permissionStore.saveChatLevel(userId, sessionId, level);
        log.info("[permission] 会话权限档位已切换：sessionId={}，level={}，mode={}，askRules={}，denyRules={}",
                sessionId, level.value(), next.getMode(),
                next.getAskRules().size(), next.getDenyRules().size());
        return level;
    }

    /**
     * 按规则推导档位（没有显式档位时的兜底）。
     *
     * @param state 权限上下文，可为空
     * @return 推导出的档位
     */
    static ChatPermissionLevel derive(PermissionContextState state) {
        if (state == null) {
            return ChatPermissionLevel.ASK;
        }
        PermissionMode mode = state.getMode();
        if (mode == PermissionMode.ACCEPT_EDITS) {
            return ChatPermissionLevel.ACCEPT_EDITS;
        }
        if (mode == PermissionMode.EXPLORE) {
            return ChatPermissionLevel.EXPLORE;
        }
        if (mode == PermissionMode.DONT_ASK) {
            return ChatPermissionLevel.DONT_ASK;
        }
        if (!state.getAskRules().isEmpty()) {
            return ChatPermissionLevel.ASK;
        }
        if (mode == PermissionMode.BYPASS) {
            return state.getDenyRules().isEmpty() ? ChatPermissionLevel.FULL : ChatPermissionLevel.AUTO;
        }
        // 非 BYPASS 且没有 ASK 规则：未命中规则的调用仍会走默认 ASK。
        return ChatPermissionLevel.ASK;
    }

    /**
     * 按目标档位重写权限上下文。
     *
     * @param base     会话现有权限上下文，可为空
     * @param template 默认权限模板，可为空
     * @param level    目标档位
     * @return 新的权限上下文
     */
    static PermissionContextState rewrite(
            PermissionContextState base, PermissionContextState template, ChatPermissionLevel level) {
        PermissionMode mode = switch (level) {
            case ASK -> PermissionMode.DEFAULT;
            case AUTO, FULL -> PermissionMode.BYPASS;
            case ACCEPT_EDITS -> PermissionMode.ACCEPT_EDITS;
            case EXPLORE -> PermissionMode.EXPLORE;
            case DONT_ASK -> PermissionMode.DONT_ASK;
        };
        PermissionContextState.Builder builder = PermissionContextState.builder().mode(mode);

        // 工作目录与 ALLOW 规则始终保留（会话现有 ∪ 模板），避免丢失 HITL 追加的放行规则。
        mergeWorkingDirectories(builder, base, template);
        mergeRules(builder, base, template, RuleTable.ALLOW);
        switch (level) {
            case ASK, ACCEPT_EDITS -> {
                mergeRules(builder, base, template, RuleTable.ASK);
                mergeRules(builder, base, template, RuleTable.DENY);
            }
            case AUTO, EXPLORE, DONT_ASK -> mergeRules(builder, base, template, RuleTable.DENY);
            case FULL -> {
                // FULL：ASK 与 DENY 规则都不写入，等价于全部放行。
            }
        }
        return builder.build();
    }

    private static void mergeWorkingDirectories(
            PermissionContextState.Builder builder,
            PermissionContextState base,
            PermissionContextState template) {
        Map<String, AdditionalWorkingDirectory> merged = new LinkedHashMap<>();
        if (template != null) {
            merged.putAll(template.getWorkingDirectories());
        }
        if (base != null) {
            merged.putAll(base.getWorkingDirectories());
        }
        merged.forEach(builder::addWorkingDirectory);
    }

    private static void mergeRules(
            PermissionContextState.Builder builder,
            PermissionContextState base,
            PermissionContextState template,
            RuleTable table) {
        Map<String, Set<PermissionRule>> merged = new LinkedHashMap<>();
        if (template != null) {
            table.read(template).forEach((tool, rules) ->
                    merged.computeIfAbsent(tool, key -> new LinkedHashSet<>()).addAll(rules));
        }
        if (base != null) {
            table.read(base).forEach((tool, rules) ->
                    merged.computeIfAbsent(tool, key -> new LinkedHashSet<>()).addAll(rules));
        }
        merged.forEach((tool, rules) -> rules.forEach(rule -> table.add(builder, tool, rule)));
    }

    /** 规则表枚举：屏蔽 SDK 三张表在读取与写入时的差异。 */
    private enum RuleTable {
        ALLOW {
            @Override
            Map<String, List<PermissionRule>> read(PermissionContextState state) {
                return state.getAllowRules();
            }

            @Override
            void add(PermissionContextState.Builder builder, String tool, PermissionRule rule) {
                builder.addAllowRule(tool, rule);
            }
        },
        DENY {
            @Override
            Map<String, List<PermissionRule>> read(PermissionContextState state) {
                return state.getDenyRules();
            }

            @Override
            void add(PermissionContextState.Builder builder, String tool, PermissionRule rule) {
                builder.addDenyRule(tool, rule);
            }
        },
        ASK {
            @Override
            Map<String, List<PermissionRule>> read(PermissionContextState state) {
                return state.getAskRules();
            }

            @Override
            void add(PermissionContextState.Builder builder, String tool, PermissionRule rule) {
                builder.addAskRule(tool, rule);
            }
        };

        abstract Map<String, List<PermissionRule>> read(PermissionContextState state);

        abstract void add(PermissionContextState.Builder builder, String tool, PermissionRule rule);
    }

    private static void requireSession(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("sessionId 不能为空");
        }
    }
}
