package org.example.scaffold.permission;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.agentscope.core.permission.PermissionBehavior;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionMode;
import io.agentscope.core.permission.PermissionRule;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.example.scaffold.persistence.PermissionStateStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 会话权限档位测试：三档对权限规则的重写、档位持久化与按规则推导的兜底。
 */
class SessionPermissionServiceTest {

    private static final String USER_ID = "u-1";
    private static final String SESSION_ID = "s-1";

    private InMemoryPermissionStateStore store;
    private PermissionContextState template;
    private SessionPermissionService service;

    @BeforeEach
    void setUp() {
        store = new InMemoryPermissionStateStore();
        template = PermissionContextState.builder()
                .mode(PermissionMode.DEFAULT)
                .addAllowRule("calculate", rule("calculate", PermissionBehavior.ALLOW, "demo-policy"))
                .addAskRule("execute", rule("execute", PermissionBehavior.ASK, "demo-policy"))
                .addAskRule("delete_note", rule("delete_note", PermissionBehavior.ASK, "demo-policy"))
                .addDenyRule("danger", rule("danger", PermissionBehavior.DENY, "demo-policy"))
                .build();
        service = new SessionPermissionService(store, template);
    }

    @Test
    void shouldDeriveAskForNewSessionFromTemplate() {
        assertEquals(ChatPermissionLevel.ASK, service.current(USER_ID, SESSION_ID));
    }

    @Test
    void shouldClearAskRulesAndKeepDenyWhenAuto() {
        // 会话里已有一条 HITL 追加的放行规则，切换档位不能丢。
        store.save(USER_ID, SESSION_ID, PermissionContextState.builder()
                .mode(PermissionMode.DEFAULT)
                .addAllowRule("execute", rule("execute", PermissionBehavior.ALLOW, "user-confirmed"))
                .addAskRule("execute", rule("execute", PermissionBehavior.ASK, "demo-policy"))
                .build());

        service.update(USER_ID, SESSION_ID, ChatPermissionLevel.AUTO);

        PermissionContextState saved = store.find(USER_ID, SESSION_ID).orElseThrow();
        assertEquals(PermissionMode.BYPASS, saved.getMode());
        assertTrue(saved.getAskRules().isEmpty(), "无需询问必须清空 ASK 规则（ASK 规则优先于模式）");
        assertTrue(saved.getDenyRules().containsKey("danger"), "无需询问仍保留禁止规则");
        assertTrue(saved.getAllowRules().containsKey("calculate"));
        assertTrue(saved.getAllowRules().containsKey("execute"), "已有放行规则必须保留");
        assertEquals(ChatPermissionLevel.AUTO, service.current(USER_ID, SESSION_ID));
    }

    @Test
    void shouldDropAskAndDenyRulesWhenFull() {
        service.update(USER_ID, SESSION_ID, ChatPermissionLevel.FULL);

        PermissionContextState saved = store.find(USER_ID, SESSION_ID).orElseThrow();
        assertEquals(PermissionMode.BYPASS, saved.getMode());
        assertTrue(saved.getAskRules().isEmpty());
        assertTrue(saved.getDenyRules().isEmpty(), "完全访问连禁止规则也放行");
        assertTrue(saved.getAllowRules().containsKey("calculate"));
        assertEquals(ChatPermissionLevel.FULL, service.current(USER_ID, SESSION_ID));
    }

    @Test
    void shouldRestoreTemplateRulesWhenSwitchingBackToAsk() {
        service.update(USER_ID, SESSION_ID, ChatPermissionLevel.FULL);
        service.update(USER_ID, SESSION_ID, ChatPermissionLevel.ASK);

        PermissionContextState saved = store.find(USER_ID, SESSION_ID).orElseThrow();
        assertEquals(PermissionMode.DEFAULT, saved.getMode());
        assertTrue(saved.getAskRules().containsKey("execute"), "切回默认询问应恢复模板 ASK 规则");
        assertTrue(saved.getAskRules().containsKey("delete_note"));
        assertTrue(saved.getDenyRules().containsKey("danger"), "切回默认询问应恢复模板 DENY 规则");
        assertEquals(ChatPermissionLevel.ASK, service.current(USER_ID, SESSION_ID));
    }

    @Test
    void shouldDeriveLevelFromRulesWhenNoExplicitLevel() {
        // 存储不支持档位持久化时（默认方法），按规则推导。
        SessionPermissionService deriving = new SessionPermissionService(new PermissionStateStore() {
            private final Map<String, PermissionContextState> states = new HashMap<>();

            @Override
            public Optional<PermissionContextState> find(String userId, String sessionId) {
                return Optional.ofNullable(states.get(sessionId));
            }

            @Override
            public void save(String userId, String sessionId, PermissionContextState state) {
                states.put(sessionId, state);
            }

            @Override
            public boolean exists(String userId, String sessionId) {
                return states.containsKey(sessionId);
            }

            @Override
            public void delete(String userId, String sessionId) {
                states.remove(sessionId);
            }

            @Override
            public Set<String> listSessionIds(String userId) {
                return states.keySet();
            }
        }, template);

        assertEquals(ChatPermissionLevel.ASK, deriving.current(USER_ID, SESSION_ID));

        deriving.update(USER_ID, SESSION_ID, ChatPermissionLevel.AUTO);
        assertEquals(ChatPermissionLevel.AUTO, deriving.current(USER_ID, SESSION_ID));

        deriving.update(USER_ID, SESSION_ID, ChatPermissionLevel.FULL);
        assertEquals(ChatPermissionLevel.FULL, deriving.current(USER_ID, SESSION_ID));
    }

    @Test
    void shouldDeriveLevelsFromStateShapes() {
        assertEquals(ChatPermissionLevel.ASK, SessionPermissionService.derive(null));
        assertEquals(
                ChatPermissionLevel.ASK,
                SessionPermissionService.derive(PermissionContextState.builder()
                        .mode(PermissionMode.BYPASS)
                        .addAskRule("execute", rule("execute", PermissionBehavior.ASK, "demo-policy"))
                        .build()));
        assertEquals(
                ChatPermissionLevel.AUTO,
                SessionPermissionService.derive(PermissionContextState.builder()
                        .mode(PermissionMode.BYPASS)
                        .addDenyRule("danger", rule("danger", PermissionBehavior.DENY, "demo-policy"))
                        .build()));
        assertEquals(
                ChatPermissionLevel.FULL,
                SessionPermissionService.derive(
                        PermissionContextState.builder().mode(PermissionMode.BYPASS).build()));
        assertEquals(
                ChatPermissionLevel.ASK,
                SessionPermissionService.derive(
                        PermissionContextState.builder().mode(PermissionMode.DEFAULT).build()));
    }

    @Test
    void shouldRejectBlankSessionAndNullLevel() {
        assertThrows(IllegalArgumentException.class, () -> service.current(USER_ID, " "));
        assertThrows(
                IllegalArgumentException.class,
                () -> service.update(USER_ID, SESSION_ID, null));
    }

    @Test
    void shouldParseLevelValues() {
        assertEquals(ChatPermissionLevel.ASK, ChatPermissionLevel.from("ASK"));
        assertEquals(ChatPermissionLevel.AUTO, ChatPermissionLevel.from(" auto "));
        assertEquals(ChatPermissionLevel.FULL, ChatPermissionLevel.from("full"));
        assertTrue(ChatPermissionLevel.tryFrom("unknown").isEmpty());
        assertTrue(ChatPermissionLevel.tryFrom(null).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> ChatPermissionLevel.from("unknown"));
        assertFalse(ChatPermissionLevel.ASK.description().isBlank());
    }

    private static PermissionRule rule(String tool, PermissionBehavior behavior, String source) {
        return new PermissionRule(tool, null, behavior, source);
    }

    /** 内存权限存储：支持档位持久化，便于断言重写结果。 */
    private static final class InMemoryPermissionStateStore implements PermissionStateStore {

        private final Map<String, PermissionContextState> states = new HashMap<>();
        private final Map<String, ChatPermissionLevel> levels = new HashMap<>();

        @Override
        public Optional<PermissionContextState> find(String userId, String sessionId) {
            return Optional.ofNullable(states.get(sessionId));
        }

        @Override
        public void save(String userId, String sessionId, PermissionContextState state) {
            states.put(sessionId, state);
        }

        @Override
        public boolean exists(String userId, String sessionId) {
            return states.containsKey(sessionId);
        }

        @Override
        public void delete(String userId, String sessionId) {
            states.remove(sessionId);
            levels.remove(sessionId);
        }

        @Override
        public Set<String> listSessionIds(String userId) {
            return states.keySet();
        }

        @Override
        public Optional<ChatPermissionLevel> findChatLevel(String userId, String sessionId) {
            return Optional.ofNullable(levels.get(sessionId));
        }

        @Override
        public void saveChatLevel(String userId, String sessionId, ChatPermissionLevel level) {
            levels.put(sessionId, level);
        }
    }
}
