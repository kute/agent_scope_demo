package org.example.scaffold.skill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.agentscope.core.skill.AgentSkill;
import io.agentscope.core.skill.repository.AgentSkillRepository;
import io.agentscope.core.skill.repository.AgentSkillRepositoryInfo;
import io.agentscope.harness.agent.HarnessAgent;
import java.util.List;
import org.example.scaffold.properties.SkillLearningProperties;
import org.example.scaffold.properties.SkillMarketProperties;
import org.example.scaffold.runtime.AgentFactory;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

/** 技能市场与技能整理组件测试：配置校验、仓库合并与维护 Agent 生命周期。 */
class SkillComponentsTest {

    @Test
    void shouldRejectInvalidMarketConfigurations() {
        SkillMarketProperties unknown = new SkillMarketProperties();
        SkillMarketProperties.Repository bad = new SkillMarketProperties.Repository();
        bad.setType("unknown");
        unknown.setRepositories(List.of(bad));
        assertThrows(IllegalArgumentException.class, () -> SkillMarketRepositoryFactory.build(unknown));

        SkillMarketProperties gitMissingUrl = new SkillMarketProperties();
        SkillMarketProperties.Repository git = new SkillMarketProperties.Repository();
        git.setType("git");
        gitMissingUrl.setRepositories(List.of(git));
        assertThrows(IllegalArgumentException.class, () -> SkillMarketRepositoryFactory.build(gitMissingUrl));

        SkillMarketProperties mysqlMissingUrl = new SkillMarketProperties();
        SkillMarketProperties.Repository mysql = new SkillMarketProperties.Repository();
        mysql.setType("mysql");
        mysqlMissingUrl.setRepositories(List.of(mysql));
        assertThrows(IllegalArgumentException.class, () -> SkillMarketRepositoryFactory.build(mysqlMissingUrl));

        SkillMarketProperties pgMissingUrl = new SkillMarketProperties();
        SkillMarketProperties.Repository pg = new SkillMarketProperties.Repository();
        pg.setType("postgresql");
        pgMissingUrl.setRepositories(List.of(pg));
        assertThrows(IllegalArgumentException.class, () -> SkillMarketRepositoryFactory.build(pgMissingUrl));
    }

    @Test
    void shouldSkipDisabledRepositories() {
        SkillMarketProperties properties = new SkillMarketProperties();
        SkillMarketProperties.Repository disabled = new SkillMarketProperties.Repository();
        disabled.setType("unknown");
        disabled.setEnabled(false);
        properties.setRepositories(List.of(disabled));
        SkillRepositoryRegistry registry = SkillMarketRepositoryFactory.build(properties);
        assertEquals(0, registry.size());
        registry.close();
    }

    @Test
    void shouldMergeSkillsWithLaterRepositoryWinning() {
        AgentSkillRepository first = repository("same", "first-only");
        AgentSkillRepository second = repository("same", "second-only");
        CompositeSkillRepository composite = new CompositeSkillRepository(List.of(first, second));

        assertEquals(3, composite.getAllSkills().size());
        assertEquals(second.getSkill("same"), composite.getSkill("same"));
        assertTrue(composite.skillExists("first-only"));
        assertFalse(composite.skillExists("missing"));
    }

    @Test
    void shouldStartAndStopMaintenanceAgentOnlyWhenCuratorEnabled() {
        AgentFactory factory = mock(AgentFactory.class);
        HarnessAgent agent = mock(HarnessAgent.class);
        when(factory.createMaintenanceAgent(org.mockito.ArgumentMatchers.any())).thenReturn(agent);
        when(agent.runCuratorOnce()).thenReturn(Mono.empty());

        SkillLearningProperties disabledCurator = new SkillLearningProperties();
        disabledCurator.setEnabled(true);
        disabledCurator.getCurator().setEnabled(false);
        SkillCuratorLifecycle idle = new SkillCuratorLifecycle(factory, disabledCurator);
        idle.start();
        assertTrue(idle.isRunning());
        verify(factory, never()).createMaintenanceAgent(org.mockito.ArgumentMatchers.any());
        idle.stop();

        SkillLearningProperties enabledCurator = new SkillLearningProperties();
        enabledCurator.setEnabled(true);
        enabledCurator.getCurator().setEnabled(true);
        SkillCuratorLifecycle lifecycle = new SkillCuratorLifecycle(factory, enabledCurator);
        lifecycle.start();
        verify(factory).createMaintenanceAgent(org.mockito.ArgumentMatchers.any());
        verify(agent, timeout(1000)).runCuratorOnce();
        lifecycle.stop();
        verify(agent).close();
        assertFalse(lifecycle.isRunning());
    }

    @Test
    void shouldIgnoreSetWriteableWhenNoWritableDelegate() {
        AgentSkillRepository readOnly = mock(AgentSkillRepository.class);
        when(readOnly.isWriteable()).thenReturn(false);
        CompositeSkillRepository composite = new CompositeSkillRepository(List.of(readOnly));
        composite.setWriteable(true);
        assertFalse(composite.isWriteable());
    }

    private static AgentSkillRepository repository(String... names) {
        List<AgentSkill> skills = java.util.Arrays.stream(names)
                .map(name -> AgentSkill.builder().name(name).description(name).skillContent("content").build())
                .toList();
        AgentSkillRepository repository = mock(AgentSkillRepository.class);
        when(repository.getAllSkills()).thenReturn(skills);
        when(repository.getAllSkillNames()).thenReturn(skills.stream().map(AgentSkill::getName).toList());
        when(repository.skillExists(org.mockito.ArgumentMatchers.anyString())).thenAnswer(invocation ->
                names.length > 0 && java.util.Arrays.asList(names).contains(invocation.getArgument(0)));
        when(repository.getSkill(org.mockito.ArgumentMatchers.anyString())).thenAnswer(invocation ->
                skills.stream().filter(skill -> skill.getName().equals(invocation.getArgument(0)))
                        .findFirst().orElse(null));
        when(repository.getRepositoryInfo()).thenReturn(new AgentSkillRepositoryInfo("test", "mock", false));
        when(repository.getSource()).thenReturn("mock");
        return repository;
    }
}
