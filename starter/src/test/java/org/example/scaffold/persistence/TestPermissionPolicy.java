package org.example.scaffold.persistence;

import io.agentscope.core.permission.AdditionalWorkingDirectory;
import io.agentscope.core.permission.PermissionBehavior;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionMode;
import io.agentscope.core.permission.PermissionRule;
import java.nio.file.Path;

/**
 * 测试用权限策略：只用于脚手架层测试，避免依赖演示层的 {@code DemoPermissionPolicy}。
 */
final class TestPermissionPolicy {

    private TestPermissionPolicy() {
    }

    static PermissionContextState create(PermissionMode mode, Path projectDir) {
        PermissionContextState.Builder builder = PermissionContextState.builder()
                .mode(mode == null ? PermissionMode.DEFAULT : mode)
                .addAllowRule("calculate", new PermissionRule(
                        "calculate", null, PermissionBehavior.ALLOW, "test-policy"))
                .addAskRule("delete_note", new PermissionRule(
                        "delete_note", null, PermissionBehavior.ASK, "test-policy"));
        if (projectDir != null) {
            builder.addWorkingDirectory(
                    projectDir.toString(),
                    new AdditionalWorkingDirectory(projectDir.toString(), "test-policy"));
        }
        return builder.build();
    }
}
