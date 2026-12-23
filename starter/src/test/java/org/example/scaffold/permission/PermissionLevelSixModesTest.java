package org.example.scaffold.permission;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import org.junit.jupiter.api.Test;

/** 6 档权限模式测试：解析、推导与规则重写语义。 */
class PermissionLevelSixModesTest {

    private static final String USER = "u-1";
    private static final String SESSION = "s-1";

    private static PermissionContextState base() {
        return PermissionContextState.builder()
                .mode(PermissionMode.DEFAULT)
                .addAllowRule("read_file", new PermissionRule("read_file", null, PermissionBehavior.ALLOW, "test"))
                .addAskRule("execute", new PermissionRule("execute", null, PermissionBehavior.ASK, "test"))
                .addDenyRule("danger", new PermissionRule("danger", null, PermissionBehavior.DENY, "test"))
                .build();
    }

    @Test
    void shouldSupportAllSixLevels() {
        assertEquals(6, ChatPermissionLevel.values().length);
        for (String value : new String[]{"ask", "accept_edits", "auto", "explore", "dont_ask", "full"}) {
            assertEquals(value, ChatPermissionLevel.from(value).value());
        }
        assertThrows(IllegalArgumentException.class, () -> ChatPermissionLevel.from("unknown"));
    }

    @Test
    void shouldRewriteModesAndRulesForNewLevels() {
        PermissionContextState accept = SessionPermissionService.rewrite(
                base(), base(), ChatPermissionLevel.ACCEPT_EDITS);
        assertEquals(PermissionMode.ACCEPT_EDITS, accept.getMode());
        assertTrue(accept.getAskRules().containsKey("execute"));
        assertTrue(accept.getDenyRules().containsKey("danger"));

        PermissionContextState explore = SessionPermissionService.rewrite(
                base(), base(), ChatPermissionLevel.EXPLORE);
        assertEquals(PermissionMode.EXPLORE, explore.getMode());
        assertTrue(explore.getAskRules().isEmpty());
        assertTrue(explore.getDenyRules().containsKey("danger"));

        PermissionContextState dontAsk = SessionPermissionService.rewrite(
                base(), base(), ChatPermissionLevel.DONT_ASK);
        assertEquals(PermissionMode.DONT_ASK, dontAsk.getMode());
        assertTrue(dontAsk.getAskRules().isEmpty());
        assertTrue(dontAsk.getDenyRules().containsKey("danger"));

        assertEquals(ChatPermissionLevel.ACCEPT_EDITS, SessionPermissionService.derive(accept));
        assertEquals(ChatPermissionLevel.EXPLORE, SessionPermissionService.derive(explore));
        assertEquals(ChatPermissionLevel.DONT_ASK, SessionPermissionService.derive(dontAsk));
    }

    @Test
    void shouldPersistNewLevelInInMemoryStore() {
        PermissionStateStore store = new PermissionStateStore() {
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
        };
        SessionPermissionService service = new SessionPermissionService(store, base());
        service.update(USER, SESSION, ChatPermissionLevel.DONT_ASK);
        assertEquals(ChatPermissionLevel.DONT_ASK, service.current(USER, SESSION));
        assertEquals(PermissionMode.DONT_ASK,
                store.find(USER, SESSION).orElseThrow().getMode());
    }
}
