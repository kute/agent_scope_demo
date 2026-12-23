package org.example.scaffold.config;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * 运行期相对路径归一化处理器：无论从仓库根目录还是子模块目录（如 {@code starter/}）启动，
 * 数据库、工作区、附件目录、审计日志等相对路径都统一解析到仓库根目录，避免在子模块下生成空的
 * {@code starter/.agentscope/agentscope.db} 导致「表未初始化」。
 *
 * <p>仓库根目录判定：从进程工作目录逐级向上查找同时包含 {@code pom.xml} 与 {@code .git} 的目录；
 * 未找到时回退到当前工作目录（兼容可执行 JAR 部署在任意目录的场景）。
 * 同时写入系统属性 {@code agentscope.home}，供 {@code log4j2.properties} 拼接日志文件路径。
 */
public class RuntimePathEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    /** 仓库根目录系统属性名，日志配置通过 {@code ${sys:agentscope.home}} 引用。 */
    public static final String HOME_PROPERTY = "agentscope.home";

    /** 归一化后的属性源名称（优先级最高，保证覆盖原始相对路径配置）。 */
    private static final String PROPERTY_SOURCE_NAME = "agentscopeRuntimePaths";

    /** SQLite JDBC URL 前缀。 */
    private static final String SQLITE_URL_PREFIX = "jdbc:sqlite:";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        Path startDir = Path.of(System.getProperty("user.dir", ".")).toAbsolutePath().normalize();
        Path home = resolveProjectHome(startDir);
        System.setProperty(HOME_PROPERTY, home.toString());

        Map<String, Object> normalized = new HashMap<>();
        String sqliteUrl = normalizeSqliteUrl(environment.getProperty("spring.datasource.url"), home);
        if (sqliteUrl != null) {
            normalized.put("spring.datasource.url", sqliteUrl);
        }
        normalizePathProperty(environment, normalized, "demo.agent.workspace", home);
        normalizePathProperty(environment, normalized, "demo.attachment.local-dir", home);
        normalizePathProperty(environment, normalized, "demo.admin.audit-log-file", home);

        if (!normalized.isEmpty()) {
            environment.getPropertySources().addFirst(new MapPropertySource(PROPERTY_SOURCE_NAME, normalized));
        }
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }

    /**
     * 从起始目录逐级向上查找仓库根目录。
     *
     * @param startDir 起始目录（通常是进程工作目录）
     * @return 仓库根目录；未找到时返回起始目录本身
     */
    static Path resolveProjectHome(Path startDir) {
        Path current = startDir;
        while (current != null) {
            if (Files.isRegularFile(current.resolve("pom.xml")) && Files.exists(current.resolve(".git"))) {
                return current;
            }
            current = current.getParent();
        }
        return startDir;
    }

    /**
     * 将相对路径的 SQLite JDBC URL 归一化为基于仓库根目录的绝对路径。
     *
     * @param url 原始 JDBC URL
     * @param home 仓库根目录
     * @return 归一化后的 URL；非 SQLite URL 或已是绝对路径/内存库时返回 {@code null}
     */
    static String normalizeSqliteUrl(String url, Path home) {
        if (url == null || !url.startsWith(SQLITE_URL_PREFIX)) {
            return null;
        }
        String raw = url.substring(SQLITE_URL_PREFIX.length());
        int queryIndex = raw.indexOf('?');
        String pathPart = queryIndex >= 0 ? raw.substring(0, queryIndex) : raw;
        String queryPart = queryIndex >= 0 ? raw.substring(queryIndex) : "";
        if (pathPart.isBlank()
                || pathPart.startsWith(":memory:")
                || pathPart.startsWith("file:")
                || isAbsolutePath(pathPart)) {
            return null;
        }
        return SQLITE_URL_PREFIX + resolveRelative(pathPart, home) + queryPart;
    }

    /**
     * 归一化单个路径属性：相对路径按仓库根目录解析，绝对路径保持不变。
     *
     * @param environment 环境
     * @param normalized 待追加的归一化属性
     * @param key 属性名
     * @param home 仓库根目录
     */
    private static void normalizePathProperty(
            ConfigurableEnvironment environment, Map<String, Object> normalized, String key, Path home) {
        String value = environment.getProperty(key);
        if (value == null || value.isBlank() || isAbsolutePath(value.trim())) {
            return;
        }
        normalized.put(key, resolveRelative(value.trim(), home));
    }

    /** 判断路径是否为绝对路径（兼容 Unix 与 Windows 盘符）。 */
    private static boolean isAbsolutePath(String path) {
        return path.startsWith("/")
                || path.startsWith("\\")
                || path.matches("^[A-Za-z]:[\\\\/].*");
    }

    /** 将相对路径解析为基于仓库根目录的绝对路径字符串。 */
    private static String resolveRelative(String relative, Path home) {
        return home.resolve(relative).normalize().toString();
    }
}
