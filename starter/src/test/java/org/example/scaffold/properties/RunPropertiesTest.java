package org.example.scaffold.properties;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/**
 * 异步 run 配置测试：默认值、kebab-case 绑定与关键约束校验。
 */
class RunPropertiesTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(TestConfig.class);

    @Test
    void shouldUseSafeDefaults() {
        RunProperties p = new RunProperties();
        assertThat(p.getRole()).isEqualTo("all");
        assertThat(p.getQueue()).isEqualTo("kafka");
        assertThat(p.getEventLog()).isEqualTo("kafka");
        assertThat(p.getDefaultUserId()).isEqualTo("local-user");
        assertThat(p.getMaxActivePerUser()).isEqualTo(2);
        assertThat(p.getCreateRateLimitPerMinute()).isEqualTo(30);
        assertThat(p.getMaxInputChars()).isEqualTo(8000);
        assertThat(p.getMaxAttempts()).isEqualTo(3);
        assertThat(p.getRunTimeout()).isEqualTo(Duration.ofMinutes(30));
        assertThat(p.getLeaseDuration()).isEqualTo(Duration.ofSeconds(60));
        assertThat(p.getLeaseRenewInterval()).isEqualTo(Duration.ofSeconds(15));
        assertThat(p.getReaperInterval()).isEqualTo(Duration.ofSeconds(15));
        assertThat(p.getQueuedStaleThreshold()).isEqualTo(Duration.ofSeconds(30));
        assertThat(p.getShutdownGrace()).isEqualTo(Duration.ofSeconds(20));
        assertThat(p.getSseHeartbeat()).isEqualTo(Duration.ofSeconds(15));
        assertThat(p.getSseIdleDbCheck()).isEqualTo(Duration.ofSeconds(5));
        assertThat(p.getEventCoalesceWindow()).isEqualTo(Duration.ofMillis(80));
        assertThat(p.getEventCoalesceMaxChars()).isEqualTo(512);
        assertThat(p.getMemoryQueueCapacity()).isEqualTo(1000);
        assertThat(p.getMemoryEventMaxEvents()).isEqualTo(10000);
        assertThat(p.getMemoryEventRetention()).isEqualTo(Duration.ofHours(2));

        RunProperties.Kafka kafka = p.getKafka();
        assertThat(kafka.getCommandsTopic()).isEqualTo("agent.runs.commands");
        assertThat(kafka.getEventsTopic()).isEqualTo("agent.runs.events");
        assertThat(kafka.getDltTopic()).isEqualTo("agent.runs.commands.dlt");
        assertThat(kafka.getConsumerGroupId()).isEqualTo("agent-run-worker");
        assertThat(kafka.getTopicPartitions()).isEqualTo(6);
        assertThat(kafka.getTopicReplicas()).isEqualTo(1);
        assertThat(kafka.getCommandsRetention()).isEqualTo(Duration.ofDays(7));
        assertThat(kafka.getEventsRetention()).isEqualTo(Duration.ofHours(2));
        assertThat(kafka.getDltRetention()).isEqualTo(Duration.ofDays(14));
        assertThat(kafka.getProduceTimeout()).isEqualTo(Duration.ofSeconds(10));
        assertThat(kafka.getConsumerConcurrency()).isEqualTo(2);
        assertThat(kafka.getMaxPollRecords()).isEqualTo(1);
        assertThat(kafka.isAutoCreateTopics()).isTrue();
        assertThat(kafka.isTopicCleanupPolicyCompactDelete()).isFalse();
    }

    @Test
    void shouldBindKebabCaseProperties() {
        contextRunner
                .withPropertyValues(
                        "demo.run.role=worker",
                        "demo.run.queue=memory",
                        "demo.run.event-log=memory",
                        "demo.run.default-user-id=alice",
                        "demo.run.max-active-per-user=5",
                        "demo.run.create-rate-limit-per-minute=12",
                        "demo.run.max-input-chars=2048",
                        "demo.run.max-attempts=4",
                        "demo.run.run-timeout=5m",
                        "demo.run.lease-duration=2m",
                        "demo.run.lease-renew-interval=20s",
                        "demo.run.reaper-interval=7s",
                        "demo.run.queued-stale-threshold=11s",
                        "demo.run.shutdown-grace=3s",
                        "demo.run.sse-heartbeat=1s",
                        "demo.run.sse-idle-db-check=2s",
                        "demo.run.event-coalesce-window=250ms",
                        "demo.run.event-coalesce-max-chars=128",
                        "demo.run.memory-queue-capacity=10",
                        "demo.run.memory-event-max-events=20",
                        "demo.run.memory-event-retention=1h",
                        "demo.run.kafka.commands-topic=my.commands",
                        "demo.run.kafka.events-topic=my.events",
                        "demo.run.kafka.dlt-topic=my.dlt",
                        "demo.run.kafka.consumer-group-id=my-group",
                        "demo.run.kafka.topic-partitions=3",
                        "demo.run.kafka.topic-replicas=2",
                        "demo.run.kafka.commands-retention=3d",
                        "demo.run.kafka.events-retention=30m",
                        "demo.run.kafka.dlt-retention=10d",
                        "demo.run.kafka.produce-timeout=3s",
                        "demo.run.kafka.consumer-concurrency=4",
                        "demo.run.kafka.max-poll-records=8",
                        "demo.run.kafka.auto-create-topics=false",
                        "demo.run.kafka.topic-cleanup-policy-compact-delete=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    RunProperties p = context.getBean(RunProperties.class);
                    assertThat(p.getRole()).isEqualTo("worker");
                    assertThat(p.getQueue()).isEqualTo("memory");
                    assertThat(p.getEventLog()).isEqualTo("memory");
                    assertThat(p.getDefaultUserId()).isEqualTo("alice");
                    assertThat(p.getMaxActivePerUser()).isEqualTo(5);
                    assertThat(p.getCreateRateLimitPerMinute()).isEqualTo(12);
                    assertThat(p.getMaxInputChars()).isEqualTo(2048);
                    assertThat(p.getMaxAttempts()).isEqualTo(4);
                    assertThat(p.getRunTimeout()).isEqualTo(Duration.ofMinutes(5));
                    assertThat(p.getLeaseDuration()).isEqualTo(Duration.ofMinutes(2));
                    assertThat(p.getLeaseRenewInterval()).isEqualTo(Duration.ofSeconds(20));
                    assertThat(p.getReaperInterval()).isEqualTo(Duration.ofSeconds(7));
                    assertThat(p.getQueuedStaleThreshold()).isEqualTo(Duration.ofSeconds(11));
                    assertThat(p.getShutdownGrace()).isEqualTo(Duration.ofSeconds(3));
                    assertThat(p.getSseHeartbeat()).isEqualTo(Duration.ofSeconds(1));
                    assertThat(p.getSseIdleDbCheck()).isEqualTo(Duration.ofSeconds(2));
                    assertThat(p.getEventCoalesceWindow()).isEqualTo(Duration.ofMillis(250));
                    assertThat(p.getEventCoalesceMaxChars()).isEqualTo(128);
                    assertThat(p.getMemoryQueueCapacity()).isEqualTo(10);
                    assertThat(p.getMemoryEventMaxEvents()).isEqualTo(20);
                    assertThat(p.getMemoryEventRetention()).isEqualTo(Duration.ofHours(1));

                    RunProperties.Kafka kafka = p.getKafka();
                    assertThat(kafka.getCommandsTopic()).isEqualTo("my.commands");
                    assertThat(kafka.getEventsTopic()).isEqualTo("my.events");
                    assertThat(kafka.getDltTopic()).isEqualTo("my.dlt");
                    assertThat(kafka.getConsumerGroupId()).isEqualTo("my-group");
                    assertThat(kafka.getTopicPartitions()).isEqualTo(3);
                    assertThat(kafka.getTopicReplicas()).isEqualTo(2);
                    assertThat(kafka.getCommandsRetention()).isEqualTo(Duration.ofDays(3));
                    assertThat(kafka.getEventsRetention()).isEqualTo(Duration.ofMinutes(30));
                    assertThat(kafka.getDltRetention()).isEqualTo(Duration.ofDays(10));
                    assertThat(kafka.getProduceTimeout()).isEqualTo(Duration.ofSeconds(3));
                    assertThat(kafka.getConsumerConcurrency()).isEqualTo(4);
                    assertThat(kafka.getMaxPollRecords()).isEqualTo(8);
                    assertThat(kafka.isAutoCreateTopics()).isFalse();
                    assertThat(kafka.isTopicCleanupPolicyCompactDelete()).isTrue();
                });
    }

    @Test
    void invalidValuesShouldFailBindingValidation() {
        for (String property : new String[] {
                "demo.run.role=invalid",
                "demo.run.queue=redis",
                "demo.run.event-log=redis",
                "demo.run.default-user-id= ",
                "demo.run.max-active-per-user=0",
                "demo.run.create-rate-limit-per-minute=0",
                "demo.run.max-input-chars=0",
                "demo.run.max-attempts=0",
                "demo.run.event-coalesce-max-chars=0",
                "demo.run.memory-queue-capacity=0",
                "demo.run.memory-event-max-events=0",
                "demo.run.kafka.commands-topic= ",
                "demo.run.kafka.topic-partitions=0",
                "demo.run.kafka.topic-replicas=0",
                "demo.run.kafka.consumer-concurrency=0",
                "demo.run.kafka.max-poll-records=0"
        }) {
            contextRunner
                    .withPropertyValues(property)
                    .run(context -> assertThat(context)
                            .as("非法配置应导致启动校验失败: %s", property)
                            .hasFailed());
        }
    }

    @Configuration
    @EnableConfigurationProperties(RunProperties.class)
    static class TestConfig {
    }
}
