package org.example.demo.init;

import io.agentscope.core.permission.AdditionalWorkingDirectory;
import io.agentscope.core.permission.PermissionBehavior;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionMode;
import io.agentscope.core.permission.PermissionRule;
import java.nio.file.Path;
import java.util.Map;

/**
 * 演示初始化：默认权限模板（演示层内容，生产环境应替换为真实权限策略或提前配置好）。
 *
 * <p>AgentScope 的权限系统由三部分协作：
 * <ol>
 *   <li><b>规则（Rule）</b>：{@link PermissionRule} 把“工具名 + 参数匹配模式”映射为
 *       {@link PermissionBehavior}：ALLOW / DENY / ASK；</li>
 *   <li><b>模式（Mode）</b>：{@link PermissionMode} 决定规则未命中时的默认策略：</li>
 *   <li><b>工具内置检查</b>：工具可重写 {@code checkPermissions(...)} 返回
 *       ALLOW / DENY / ASK / PASSTHROUGH；内置检查优先级最高，BYPASS 模式也无法绕过。</li>
 * </ol>
 *
 * <p>最终决策为 ASK 时，Agent 会暂停并发出 {@code RequireUserConfirmEvent}，
 * 调用方收集用户确认结果后通过 {@code Msg.METADATA_CONFIRM_RESULTS} 恢复执行。
 */
public final class DemoPermissionPolicy {

    private DemoPermissionPolicy() {
    }

    /**
     * 构建演示用权限上下文。
     *
     * <p>规则说明：
     * <ul>
     *   <li>{@code get_current_time} / {@code calculate} / {@code save_note}：低风险操作，ALLOW；</li>
     *   <li>{@code memory_save} / {@code memory_get}：Harness 长期记忆读写，Channel 演示为无人值守调用，
     *       无人类确认，需显式 ALLOW；</li>
     *   <li>{@code delete_note}：显式 ASK，必须经过用户确认（工具内置检查也会返回 ASK/DENY）；</li>
     *   <li>{@code execute}（Harness 内置 shell 工具）：显式 ASK，避免模型擅自执行本机命令。</li>
     * </ul>
     *
     * @param mode       初始权限模式
     * @param projectDir 允许访问的项目目录（作为额外工作目录）
     */
    public static PermissionContextState create(PermissionMode mode, Path projectDir) {
        PermissionContextState.Builder builder = PermissionContextState.builder()
                .mode(mode == null ? PermissionMode.DEFAULT : mode)
                .addAllowRule(
                        "get_current_time",
                        new PermissionRule("get_current_time", null, PermissionBehavior.ALLOW, "demo-policy"))
                .addAllowRule(
                        "calculate",
                        new PermissionRule("calculate", null, PermissionBehavior.ALLOW, "demo-policy"))
                .addAllowRule(
                        "save_note",
                        new PermissionRule("save_note", null, PermissionBehavior.ALLOW, "demo-policy"))
                .addAllowRule(
                        "memory_save",
                        new PermissionRule("memory_save", null, PermissionBehavior.ALLOW, "demo-policy"))
                .addAllowRule(
                        "memory_get",
                        new PermissionRule("memory_get", null, PermissionBehavior.ALLOW, "demo-policy"))
                .addAskRule(
                        "delete_note",
                        new PermissionRule("delete_note", null, PermissionBehavior.ASK, "demo-policy"))
                .addAskRule(
                        "execute",
                        new PermissionRule("execute", null, PermissionBehavior.ASK, "demo-policy"));

        if (projectDir != null) {
            builder.addWorkingDirectory(
                    projectDir.toString(),
                    new AdditionalWorkingDirectory(projectDir.toString(), "projectSettings"));
        }
        return builder.build();
    }

    /** 打印权限上下文的可读摘要，便于在演示中观察配置结果。 */
    public static String describe(PermissionContextState state) {
        if (state == null) {
            return "(未配置权限上下文)";
        }
        return "模式=" + state.getMode() + '\n'
                + "ALLOW 规则=" + ruleNames(state.getAllowRules()) + '\n'
                + "ASK   规则=" + ruleNames(state.getAskRules()) + '\n'
                + "DENY  规则=" + ruleNames(state.getDenyRules());
    }

    private static String ruleNames(Map<String, ?> rules) {
        return rules == null || rules.isEmpty() ? "[]" : rules.keySet().toString();
    }
}
