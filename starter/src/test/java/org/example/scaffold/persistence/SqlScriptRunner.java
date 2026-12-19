package org.example.scaffold.persistence;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;

/**
 * 测试辅助：模拟部署方的数据库初始化步骤，执行 {@code resources/db/schema-*.sql}。
 *
 * <p>应用本身不会自动建表，所有测试库都必须先执行初始化脚本，与 README「数据库初始化」保持一致。
 */
public final class SqlScriptRunner {

    private SqlScriptRunner() {
    }

    /** 读取并执行 classpath 下的 SQL 初始化脚本（按分号拆分语句，忽略 {@code --} 注释行）。 */
    public static void execute(DataSource dataSource, String classpathScript) {
        for (String sql : loadStatements(classpathScript)) {
            try (Connection connection = dataSource.getConnection();
                    Statement statement = connection.createStatement()) {
                statement.execute(sql);
            } catch (SQLException e) {
                throw new IllegalStateException(
                        "执行初始化脚本失败: " + classpathScript + " -> " + sql, e);
            }
        }
    }

    private static List<String> loadStatements(String classpathScript) {
        try (InputStream in = SqlScriptRunner.class.getClassLoader()
                .getResourceAsStream(classpathScript)) {
            if (in == null) {
                throw new IllegalArgumentException("找不到初始化脚本: " + classpathScript);
            }
            String script = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            return splitStatements(script);
        } catch (IOException e) {
            throw new IllegalStateException("读取初始化脚本失败: " + classpathScript, e);
        }
    }

    private static List<String> splitStatements(String script) {
        StringBuilder cleaned = new StringBuilder();
        for (String line : script.split("\n")) {
            if (line.trim().startsWith("--")) {
                continue;
            }
            cleaned.append(line).append('\n');
        }
        List<String> statements = new ArrayList<>();
        for (String part : cleaned.toString().split(";")) {
            String sql = part.trim();
            if (!sql.isEmpty()) {
                statements.add(sql);
            }
        }
        return statements;
    }
}
