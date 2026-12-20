package org.example.scaffold.runtime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 分层边界测试：{@code runtime.contract} 只能依赖 JDK / Reactor / AgentScope，
 * 不得依赖运行时实现、聊天/Worker、Controller 或持久化层。
 */
class RuntimeBoundaryTest {

    private static final List<String> FORBIDDEN_PREFIXES = List.of(
            "org.example.scaffold.runtime.AgentFactory",
            "org.example.scaffold.runtime.DefaultAgentRuntime",
            "org.example.scaffold.runtime.AgentEventMapper",
            "org.example.scaffold.runtime.RuntimeConfiguration",
            "org.example.scaffold.chat.",
            "org.example.scaffold.controller.",
            "org.example.scaffold.persistence.",
            "org.example.scaffold.demo.");

    @Test
    void contractPackageShouldNotDependOnImplementationPackages() throws Exception {
        ClassLoader classLoader = RuntimeBoundaryTest.class.getClassLoader();
        URL resource = classLoader.getResource("org/example/scaffold/runtime/contract");
        assertTrue(resource != null, "找不到 contract 包资源");

        File directory = new File(resource.toURI());
        File[] classFiles = directory.listFiles((dir, name) -> name.endsWith(".class"));
        assertTrue(classFiles != null && classFiles.length > 0, "contract 包下没有类文件");

        List<String> violations = new ArrayList<>();
        for (File classFile : classFiles) {
            String className = "org.example.scaffold.runtime.contract."
                    + classFile.getName().replace(".class", "");
            Class<?> type = Class.forName(className);
            checkType(type, className, violations);
            for (Field field : type.getDeclaredFields()) {
                checkName(field.getType().getName(), className + "#" + field.getName(), violations);
            }
            for (Method method : type.getDeclaredMethods()) {
                checkName(method.getReturnType().getName(), className + "#" + method.getName(), violations);
                for (Class<?> parameter : method.getParameterTypes()) {
                    checkName(parameter.getName(), className + "#" + method.getName(), violations);
                }
            }
            for (Class<?> iface : type.getInterfaces()) {
                checkName(iface.getName(), className, violations);
            }
            checkName(type.getSuperclass() == null ? "" : type.getSuperclass().getName(), className, violations);
        }

        assertTrue(violations.isEmpty(), "contract 层出现非法依赖：" + violations);
    }

    private static void checkType(Class<?> type, String owner, List<String> violations) {
        // 仅提示性检查：确保 contract 包内类都位于允许的包路径下。
        assertFalse(type.getPackageName().isBlank(), owner + " 缺少包声明");
    }

    private static void checkName(String referencedType, String owner, List<String> violations) {
        for (String prefix : FORBIDDEN_PREFIXES) {
            if (referencedType.startsWith(prefix)) {
                violations.add(owner + " -> " + referencedType);
            }
        }
    }
}
