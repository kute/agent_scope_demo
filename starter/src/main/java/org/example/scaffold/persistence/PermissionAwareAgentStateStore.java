package org.example.scaffold.persistence;

import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.state.AgentState;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.core.state.State;
import io.agentscope.core.state.VersionedState;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 权限感知的 {@link AgentStateStore} 装饰器：把数据库状态存储与独立的权限状态存储组合起来。
 *
 * <p>它解决两个问题：
 * <ol>
 *   <li><b>新会话权限初始化</b>：新会话首次加载时，从权限表读取该会话权限状态；不存在则使用
 *       配置中的默认权限模板（{@link #defaultPermission}），并以此构造初始 {@link AgentState}；</li>
 *   <li><b>权限变更自动落库</b>：每次保存 {@code agent_state} 时，把其中的
 *       {@code permissionContext} 同步写入权限表，因此 {@code /perm} 切换模式、
 *       HITL 确认后追加的 ALLOW 规则都会与 AgentState 一起持久化到数据库。</li>
 * </ol>
 *
 * <p>为什么不在 {@code HarnessAgent.builder()} 里直接设置 {@code permissionContext}：
 * AgentScope 2.0.5 的 {@code ReActAgent} 在启动后首次加载某个会话时，只要 builder 提供了初始权限，
 * 就会用它覆盖从 AgentStateStore 中加载出的权限上下文。这样数据库里已持久化的权限模式
 * （例如上次退出前的 {@code BYPASS}）在应用重启后会被静态默认模板覆盖掉。
 * 因此这里不向 builder 传权限模板，而是由本装饰器仅在“新会话”场景注入默认权限；
 * 已有会话一律以数据库权限表为准，从而保证权限状态真正跨重启持久化。
 */
public class PermissionAwareAgentStateStore implements AgentStateStore {

    /** AgentState 在存储中的 key（与 ReActAgent 内部约定一致）。 */
    private static final String AGENT_STATE_KEY = "agent_state";

    private final AgentStateStore delegate;
    private final PermissionStateStore permissionStore;
    private final PermissionContextState defaultPermission;

    public PermissionAwareAgentStateStore(
            AgentStateStore delegate,
            PermissionStateStore permissionStore,
            PermissionContextState defaultPermission) {
        this.delegate = Objects.requireNonNull(delegate, "delegate 不能为空");
        this.permissionStore = Objects.requireNonNull(permissionStore, "permissionStore 不能为空");
        this.defaultPermission = Objects.requireNonNull(defaultPermission, "defaultPermission 不能为空");
    }

    @Override
    public void save(String userId, String sessionId, String key, State value) {
        delegate.save(userId, sessionId, key, value);
        syncPermission(userId, sessionId, key, value);
    }

    @Override
    public boolean supportsVersioning() {
        return delegate.supportsVersioning();
    }

    @Override
    public <T extends State> VersionedState<T> getVersioned(
            String userId, String sessionId, String key, Class<T> type) {
        if (!isAgentState(key, type)) {
            return delegate.getVersioned(userId, sessionId, key, type);
        }
        VersionedState<AgentState> loaded =
                delegate.getVersioned(userId, sessionId, key, AgentState.class);
        AgentState state;
        long version;
        if (loaded.isPresent()) {
            state = loaded.value();
            version = loaded.version();
            // 权限表优先：数据库中的权限状态（模式/规则）以独立表为准，并回填到加载的 AgentState。
            Optional<PermissionContextState> persistedPermission =
                    permissionStore.find(userId, sessionId);
            if (persistedPermission.isPresent()) {
                state.setPermissionContext(persistedPermission.get());
            } else if (!state.getPermissionContext().isTrivial()) {
                // 兼容仅有 agent_state、权限表尚未落库的历史数据：补写权限表。
                permissionStore.save(userId, sessionId, state.getPermissionContext());
            } else if (!defaultPermission.isTrivial()) {
                // AgentState 里的权限上下文是反序列化生成的空模板（trivial），且权限表没有记录：
                // 按历史数据缺少权限上下文处理，注入默认权限并落库，保证后续读取一致。
                state.setPermissionContext(defaultPermission);
                permissionStore.save(userId, sessionId, defaultPermission);
            }
        } else {
            // 新会话：优先读权限表，否则使用默认权限模板。
            PermissionContextState permission = permissionStore.find(userId, sessionId)
                    .orElse(defaultPermission);
            AgentState.Builder builder = AgentState.builder()
                    .sessionId(sessionId)
                    .permissionContext(permission);
            if (userId != null) {
                builder.userId(userId);
            }
            state = builder.build();
            version = delegate.supportsVersioning() ? 0L : AgentStateStore.UNVERSIONED;
        }
        @SuppressWarnings("unchecked")
        T result = (T) state;
        return new VersionedState<>(result, version);
    }

    @Override
    public long saveIfVersion(
            String userId, String sessionId, String key, State value, long expectedVersion) {
        long result = delegate.saveIfVersion(userId, sessionId, key, value, expectedVersion);
        boolean success = !delegate.supportsVersioning()
                || result != AgentStateStore.UNVERSIONED;
        if (success) {
            syncPermission(userId, sessionId, key, value);
        }
        return result;
    }

    @Override
    public void save(String userId, String sessionId, String key, List<? extends State> values) {
        delegate.save(userId, sessionId, key, values);
    }

    @Override
    public <T extends State> Optional<T> get(
            String userId, String sessionId, String key, Class<T> type) {
        if (!isAgentState(key, type)) {
            return delegate.get(userId, sessionId, key, type);
        }
        return Optional.ofNullable(
                getVersioned(userId, sessionId, key, type).value());
    }

    @Override
    public <T extends State> List<T> getList(
            String userId, String sessionId, String key, Class<T> itemType) {
        return delegate.getList(userId, sessionId, key, itemType);
    }

    @Override
    public boolean exists(String userId, String sessionId) {
        return delegate.exists(userId, sessionId);
    }

    @Override
    public void delete(String userId, String sessionId) {
        delegate.delete(userId, sessionId);
        permissionStore.delete(userId, sessionId);
    }

    @Override
    public void delete(String userId, String sessionId, String key) {
        // 按 key 删除单个状态；权限状态与会话整体生命周期一致，仅在 delete(userId, sessionId) 时清理。
        delegate.delete(userId, sessionId, key);
    }

    @Override
    public Set<String> listSessionIds(String userId) {
        return delegate.listSessionIds(userId);
    }

    @Override
    public void close() {
        delegate.close();
        permissionStore.close();
    }

    private static boolean isAgentState(String key, Class<?> type) {
        return AGENT_STATE_KEY.equals(key) && AgentState.class.isAssignableFrom(type);
    }

    private void syncPermission(
            String userId, String sessionId, String key, State value) {
        if (!AGENT_STATE_KEY.equals(key) || !(value instanceof AgentState state)) {
            return;
        }
        PermissionContextState permission = state.getPermissionContext();
        if (permission != null) {
            permissionStore.save(userId, sessionId, permission);
        }
    }
}
