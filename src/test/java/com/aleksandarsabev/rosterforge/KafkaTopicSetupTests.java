package com.aleksandarsabev.rosterforge;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.Config;
import org.apache.kafka.clients.admin.ConfigEntry;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.common.config.ConfigResource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

/** Runs docker/kafka/create-topics.sh against a real broker. */
@Testcontainers
class KafkaTopicSetupTests {

    private static final String CREW_MEMBER_EVENTS = "rosterforge.CrewMember.events";
    private static final String SCRIPT = "/tmp/scripts/create-topics.sh";
    private static final String TOPICS = "/tmp/topics";

    @Container
    static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("apache/kafka:4.0.0"))
            .withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "false");

    private static Admin admin;

    @BeforeAll
    static void setUp() {
        KAFKA.copyFileToContainer(MountableFile.forHostPath(Path.of("docker/kafka/create-topics.sh")), SCRIPT);
        KAFKA.copyFileToContainer(MountableFile.forHostPath(Path.of("docker/kafka/topics")), TOPICS);
        admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()));
    }

    @AfterAll
    static void disconnect() {
        admin.close();
    }

    @Test
    void createsTheCrewMemberTopicWithTheAdr0003Settings() throws Exception {
        ExecResult result = runSetup(TOPICS);

        assertThat(result.getExitCode()).as(result.getStderr()).isZero();
        assertThat(describe(CREW_MEMBER_EVENTS).partitions()).hasSize(6);
        assertThat(configs(CREW_MEMBER_EVENTS)).containsAllEntriesOf(Map.of(
                "cleanup.policy", "delete",
                "retention.ms", "604800000"));
    }

    @Test
    void runningAgainLeavesAnExistingTopicAsItIs() throws Exception {
        assertThat(runSetup(TOPICS).getExitCode()).isZero();
        TopicDescription before = describe(CREW_MEMBER_EVENTS);

        ExecResult again = runSetup(TOPICS);

        assertThat(again.getExitCode()).as(again.getStderr()).isZero();
        assertThat(describe(CREW_MEMBER_EVENTS).topicId()).isEqualTo(before.topicId());
    }

    @Test
    void aTopicWithAnotherPartitionCountStopsTheSetup() throws Exception {
        admin.createTopics(List.of(new NewTopic("partitions.mismatch", 3, (short) 1))).all().get();

        ExecResult result = runSetup(topicsDir("partitions.mismatch", "delete"));

        assertThat(result.getExitCode()).isNotZero();
        assertThat(result.getStderr()).contains("partitions.mismatch has 3 partitions, expected 6");
        assertThat(describe("partitions.mismatch").partitions()).hasSize(3);
    }

    @Test
    void aCompactedTopicStopsTheSetup() throws Exception {
        admin.createTopics(List.of(new NewTopic("policy.mismatch", 6, (short) 1)
                .configs(Map.of("cleanup.policy", "compact")))).all().get();

        ExecResult result = runSetup(topicsDir("policy.mismatch", "delete"));

        assertThat(result.getExitCode()).isNotZero();
        assertThat(result.getStderr()).contains("policy.mismatch has cleanup.policy=compact, expected delete");
    }

    @Test
    void changeableSettingsAreReappliedToAnExistingTopic() throws Exception {
        admin.createTopics(List.of(new NewTopic("retention.drift", 6, (short) 1)
                .configs(Map.of("retention.ms", "3600000")))).all().get();

        ExecResult result = runSetup(topicsDir("retention.drift", "delete"));

        assertThat(result.getExitCode()).as(result.getStderr()).isZero();
        assertThat(configs("retention.drift")).containsEntry("retention.ms", "604800000");
    }

    private static String topicsDir(String topic, String cleanupPolicy) {
        String dir = "/tmp/topics-" + topic;
        KAFKA.copyFileToContainer(Transferable.of("""
                TOPIC=%s
                PARTITIONS=6
                CLEANUP_POLICY=%s
                RETENTION_MS=604800000
                REPLICATION_FACTOR=1
                MIN_INSYNC_REPLICAS=1
                """.formatted(topic, cleanupPolicy)), dir + "/topic.env");
        return dir;
    }

    private static ExecResult runSetup(String topicsDir) throws Exception {
        return KAFKA.execInContainer("sh", "-c",
                "BOOTSTRAP_SERVERS=$(hostname):9093 TOPICS_DIR=" + topicsDir + " sh " + SCRIPT);
    }

    private static TopicDescription describe(String topic) throws Exception {
        return admin.describeTopics(Set.of(topic)).allTopicNames().get().get(topic);
    }

    private static Map<String, String> configs(String topic) throws Exception {
        ConfigResource resource = new ConfigResource(ConfigResource.Type.TOPIC, topic);
        Config config = admin.describeConfigs(Set.of(resource)).all().get().get(resource);
        return config.entries().stream().collect(Collectors.toMap(ConfigEntry::name, ConfigEntry::value, (a, b) -> a));
    }
}
