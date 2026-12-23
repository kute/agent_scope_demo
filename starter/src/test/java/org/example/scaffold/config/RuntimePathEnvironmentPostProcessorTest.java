package org.example.scaffold.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.mock.env.MockEnvironment;

/**
 * 运行期路径归一化测试：从子模块目录启动时相对路径应锚定到仓库根目录。
 */
class RuntimePathEnvironmentPostProcessorTest {

    @TempDir
    Path tempDir;

    /** 在临时目录下构造 仓库根/pom.xml + .git + starter/ 结构，并返回子模块目录。 */
    private Path createRepoWithStarterModule() throws IOException {
        Files.writeString(tempDir.resolve("pom.xml"), "<project/>");
        Files.createDirectories(tempDir.resolve(".git"));
        Path starter = Files.createDirectories(tempDir.resolve("starter"));
        Files.writeString(starter.resolve("pom.xml"), "<project/>");
        return starter;
    }

    @Test
    void 从子模块目录启动时应定位到仓库根目录() throws IOException {
        Path starter = createRepoWithStarterModule();
        assertThat(RuntimePathEnvironmentPostProcessor.resolveProjectHome(starter)).isEqualTo(tempDir);
        assertThat(RuntimePathEnvironmentPostProcessor.resolveProjectHome(tempDir)).isEqualTo(tempDir);
    }

    @Test
    void 非仓库目录回退到起始目录() throws IOException {
        Path plain = Files.createDirectories(tempDir.resolve("deploy/app"));
        assertThat(RuntimePathEnvironmentPostProcessor.resolveProjectHome(plain)).isEqualTo(plain);
    }

    @Test
    void SQLite相对路径应改写为仓库根下的绝对路径() throws IOException {
        Path home = tempDir.toAbsolutePath().normalize();
        assertThat(RuntimePathEnvironmentPostProcessor.normalizeSqliteUrl(
                        "jdbc:sqlite:.agentscope/agentscope.db", home))
                .isEqualTo("jdbc:sqlite:" + home.resolve(".agentscope/agentscope.db"));
        assertThat(RuntimePathEnvironmentPostProcessor.normalizeSqliteUrl(
                        "jdbc:sqlite:data/app.db?journal_mode=WAL", home))
                .isEqualTo("jdbc:sqlite:" + home.resolve("data/app.db") + "?journal_mode=WAL");
        // 绝对路径、内存库与非 SQLite URL 保持不变
        assertThat(RuntimePathEnvironmentPostProcessor.normalizeSqliteUrl(
                        "jdbc:sqlite:/var/data/app.db", home))
                .isNull();
        assertThat(RuntimePathEnvironmentPostProcessor.normalizeSqliteUrl("jdbc:sqlite::memory:", home))
                .isNull();
        assertThat(RuntimePathEnvironmentPostProcessor.normalizeSqliteUrl(
                        "jdbc:mysql://127.0.0.1:3306/demo", home))
                .isNull();
    }

    @Test
    void 后置处理应归一化数据库工作区附件与审计日志路径() throws IOException {
        Path starter = createRepoWithStarterModule();
        String previousDir = System.getProperty("user.dir");
        String previousHome = System.getProperty(RuntimePathEnvironmentPostProcessor.HOME_PROPERTY);
        try {
            System.setProperty("user.dir", starter.toString());
            MockEnvironment environment = new MockEnvironment()
                    .withProperty("spring.datasource.url", "jdbc:sqlite:.agentscope/agentscope.db")
                    .withProperty("demo.agent.workspace", ".agentscope/workspace")
                    .withProperty("demo.attachment.local-dir", ".agentscope/uploads")
                    .withProperty("demo.admin.audit-log-file", "logs/agent.log");
            new RuntimePathEnvironmentPostProcessor().postProcessEnvironment(environment, new SpringApplication());

            Path home = tempDir.toAbsolutePath().normalize();
            assertThat(environment.getProperty("spring.datasource.url"))
                    .isEqualTo("jdbc:sqlite:" + home.resolve(".agentscope/agentscope.db"));
            assertThat(environment.getProperty("demo.agent.workspace"))
                    .isEqualTo(home.resolve(".agentscope/workspace").toString());
            assertThat(environment.getProperty("demo.attachment.local-dir"))
                    .isEqualTo(home.resolve(".agentscope/uploads").toString());
            assertThat(environment.getProperty("demo.admin.audit-log-file"))
                    .isEqualTo(home.resolve("logs/agent.log").toString());
            assertThat(System.getProperty(RuntimePathEnvironmentPostProcessor.HOME_PROPERTY))
                    .isEqualTo(home.toString());
        } finally {
            System.setProperty("user.dir", previousDir);
            if (previousHome == null) {
                System.clearProperty(RuntimePathEnvironmentPostProcessor.HOME_PROPERTY);
            } else {
                System.setProperty(RuntimePathEnvironmentPostProcessor.HOME_PROPERTY, previousHome);
            }
        }
    }
}
