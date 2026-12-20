package org.example.scaffold.chat.run;

/**
 * run 生命周期状态。
 *
 * <p>活跃态（{@link #isActive()}）：{@code QUEUED / RUNNING}，对应数据库 {@code active_key='ACTIVE'}，
 * 由唯一约束保证同一会话最多一个活跃 run；终态（{@link #isTerminal()}）对应 {@code active_key=NULL}。
 * {@code WAITING_APPROVAL} 仅在 Phase 3 启用 HITL 时加入。
 */
public enum RunStatus {

    /** 已创建并入队，等待 Worker 领取。 */
    QUEUED(true, false),
    /** Worker 已领取并正在执行。 */
    RUNNING(true, false),
    /** 正常执行完成。 */
    COMPLETED(false, true),
    /** 执行失败或入队失败。 */
    FAILED(false, true),
    /** 被用户取消或执行中被取消。 */
    CANCELLED(false, true);

    /** 活跃态在 {@code active_key} 列中的固定标记。 */
    public static final String ACTIVE_KEY = "ACTIVE";

    private final boolean active;
    private final boolean terminal;

    RunStatus(boolean active, boolean terminal) {
        this.active = active;
        this.terminal = terminal;
    }

    /** 是否为活跃态（QUEUED / RUNNING）。 */
    public boolean isActive() {
        return active;
    }

    /** 是否为终态（COMPLETED / FAILED / CANCELLED）。 */
    public boolean isTerminal() {
        return terminal;
    }

    /**
     * 返回该状态对应的 {@code active_key} 值：活跃态为 {@code 'ACTIVE'}，终态为 {@code null}。
     * 插入或更新数据库时由存储层统一绑定。
     */
    public String activeKey() {
        return active ? ACTIVE_KEY : null;
    }

    /**
     * 解析数据库或外部输入的状态字符串。
     *
     * @param raw 状态文本，忽略首尾空白与大小写
     * @return 对应状态
     * @throws IllegalArgumentException 文本为空或不是已知状态
     */
    public static RunStatus parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("run 状态不能为空");
        }
        try {
            return RunStatus.valueOf(raw.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("未知的 run 状态: " + raw);
        }
    }
}
