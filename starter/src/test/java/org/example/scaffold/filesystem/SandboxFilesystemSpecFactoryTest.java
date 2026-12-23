package org.example.scaffold.filesystem;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.example.scaffold.properties.AgentProperties;
import org.example.scaffold.properties.FilesystemProperties;
import org.junit.jupiter.api.Test;

/** 文件系统规格工厂测试：remote / kubernetes 依赖校验与本地模式兼容。 */
class SandboxFilesystemSpecFactoryTest {

    @Test
    void shouldRequireDistributedStoreForRemoteMode() {
        FilesystemProperties properties = new FilesystemProperties();
        properties.setMode("remote");
        SandboxFilesystemSpecFactory factory =
                new SandboxFilesystemSpecFactory(properties, new AgentProperties(), null);
        assertThrows(IllegalStateException.class, factory::validate);
    }

    @Test
    void shouldRequireWarmPoolForKubernetesMode() {
        FilesystemProperties properties = new FilesystemProperties();
        properties.setMode("kubernetes");
        SandboxFilesystemSpecFactory factory =
                new SandboxFilesystemSpecFactory(properties, new AgentProperties(), null);
        assertThrows(IllegalStateException.class, factory::validate);
    }

    @Test
    void shouldAcceptLocalAndLegacySandboxMode() {
        FilesystemProperties local = new FilesystemProperties();
        assertDoesNotThrow(() -> new SandboxFilesystemSpecFactory(
                local, new AgentProperties(), null).validate());

        AgentProperties legacy = new AgentProperties();
        legacy.setSandboxEnabled(true);
        assertDoesNotThrow(() -> new SandboxFilesystemSpecFactory(
                local, legacy, null).validate());
    }
}
