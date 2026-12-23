package org.example.scaffold.chat.run;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.example.scaffold.chat.RecordingRunQueue;
import org.example.scaffold.chat.TestClock;
import org.example.scaffold.chat.memory.InMemoryRunEventLog;
import org.example.scaffold.common.crypto.SensitiveTextCipher;
import org.example.scaffold.persistence.SqlScriptRunner;
import org.example.scaffold.persistence.message.ConversationMessage;
import org.example.scaffold.persistence.message.JdbcConversationMessageStore;
import org.example.scaffold.persistence.run.AgentRunRecord;
import org.example.scaffold.persistence.run.JdbcAgentRunStore;
import org.example.scaffold.properties.RunProperties;
import org.example.scaffold.runtime.contract.AgentExternalExecutionResult;
import org.example.scaffold.runtime.contract.AgentRequestTool;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.sqlite.SQLiteDataSource;

/** Run 服务扩展测试：请求级工具与外部执行结果的校验、占位文案与元数据落库。 */
class ChatRunServiceExtendedTest {

    private static final String PASSWORD = "unit-test-master-password-123";
    private static final String SALT = "0123456789abcdef0123456789abcdef";

    @TempDir
    Path tempDir;

    private JdbcConversationMessageStore messageStore;
    private ChatRunService service;

    @BeforeEach
    void setUp() {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + tempDir.resolve("extended.db").toAbsolutePath());
        SqlScriptRunner.execute(dataSource, "db/schema-sqlite.sql");
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        JdbcAgentRunStore runStore = new JdbcAgentRunStore(jdbcTemplate);
        messageStore = new JdbcConversationMessageStore(
                jdbcTemplate, new SensitiveTextCipher(PASSWORD, SALT));
        TestClock clock = new TestClock(1_700_000_000_000L);
        service = new ChatRunService(
                runStore,
                messageStore,
                new RecordingRunQueue(),
                new InMemoryRunEventLog(100, java.time.Duration.ofHours(2), clock),
                new RunProperties(),
                null,
                new DataSourceTransactionManager(dataSource),
                clock);
    }

    @Test
    void shouldPersistRequestToolsAndExternalResultsWithPlaceholderInput() {
        AgentRequestTool tool = new AgentRequestTool(
                "lookup", "查询", Map.of("type", "object", "properties", Map.of()));
        AgentExternalExecutionResult result =
                new AgentExternalExecutionResult("call-1", "external_sync", "done", true);

        ChatRunService.CreateOutcome outcome = service.createRun(
                "u-1", "s-1", "", "idem-ext-1", "trace-1",
                List.of(), List.of(), List.of(tool), List.of(result));

        AgentRunRecord run = outcome.run();
        ConversationMessage input = messageStore.findById(run.inputMessageId()).orElseThrow();
        assertThat(input.content()).isEqualTo("已提交外部工具执行结果");
        assertThat(RunInputMetadataCodec.decodeRequestTools(input.metadataJson()))
                .extracting(AgentRequestTool::name).containsExactly("lookup");
        assertThat(RunInputMetadataCodec.decodeExternalExecutions(input.metadataJson()))
                .extracting(AgentExternalExecutionResult::toolCallId).containsExactly("call-1");
    }

    @Test
    void shouldRejectInvalidRequestToolsAndExternalResults() {
        assertThatThrownBy(() -> service.createRun(
                "u-1", "s-1", "hi", "idem-1", null, List.of(), List.of(),
                List.of(new AgentRequestTool("bad name", "x", Map.of())), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.createRun(
                "u-1", "s-1", "hi", "idem-2", null, List.of(), List.of(),
                List.of(new AgentRequestTool("dup", "x", Map.of()),
                        new AgentRequestTool("dup", "y", Map.of())), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.createRun(
                "u-1", "s-1", "hi", "idem-3", null, List.of(), List.of(), List.of(),
                List.of(new AgentExternalExecutionResult("call-1", null, "a", true),
                        new AgentExternalExecutionResult("call-1", null, "b", true))))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
