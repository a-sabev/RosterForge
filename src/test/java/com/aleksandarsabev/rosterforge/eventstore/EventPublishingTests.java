package com.aleksandarsabev.rosterforge.eventstore;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

import com.aleksandarsabev.rosterforge.TestcontainersConfiguration;
import com.aleksandarsabev.rosterforge.crew.event.DutyAssigned;
import com.aleksandarsabev.rosterforge.crew.event.DutyKind;
import com.aleksandarsabev.rosterforge.crew.event.DutyRole;
import com.aleksandarsabev.rosterforge.crew.persistence.CrewMemberEventSerializer;
import com.aleksandarsabev.rosterforge.eventstore.envelope.Actor;
import com.aleksandarsabev.rosterforge.eventstore.envelope.EventMetadata;

/**
 * Appends through the event store and reads the topic, with Postgres, Kafka and Kafka Connect
 * configured as in docker/ (TICKET-018, ADR-0003).
 */
@Testcontainers
@SpringBootTest
class EventPublishingTests {

    private static final String TOPIC = "rosterforge.CrewMember.events";
    private static final String CREW_MEMBER = "CrewMember";
    private static final Instant OCCURRED_AT = Instant.parse("2026-12-10T05:00:00Z");
    private static final Duration TIMEOUT = Duration.ofSeconds(60);
    private static final String DEBEZIUM_PASSWORD = UUID.randomUUID().toString();

    private static final Network NETWORK = Network.newNetwork();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(DockerImageName.parse("postgres:16"))
            .withNetwork(NETWORK)
            .withNetworkAliases("postgres")
            .withDatabaseName("rosterforge")
            .withCommand("postgres", "-c", "fsync=off", "-c", "wal_level=logical")
            .withEnv("POSTGRES_HOST_AUTH_METHOD", "trust") // see TestcontainersConfiguration
            .withInitScript("db/test-roles.sql");

    @DynamicPropertySource
    static void appRoleDataSources(DynamicPropertyRegistry registry) {
        TestcontainersConfiguration.registerAppRoleDataSources(registry, POSTGRES);
    }

    @Container
    @ServiceConnection
    static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("apache/kafka:4.0.0"))
            .withNetwork(NETWORK)
            .withListener("kafka:19092")
            .withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "false");

    // Started by hand once the schema exists and the first event is stored (see startRelay).
    private static final GenericContainer<?> CONNECT = new GenericContainer<>(DockerImageName.parse("quay.io/debezium/connect:3.4"))
            .withNetwork(NETWORK)
            .withEnv(envFile("docker/env/connect.env"))
            .withEnv("BOOTSTRAP_SERVERS", "kafka:19092")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/debezium/start-connect.sh")), "/scripts/start-connect.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/debezium/connectors")), "/connectors")
            .withCopyToContainer(Transferable.of(DEBEZIUM_PASSWORD), "/secrets/debezium/debezium_password")
            .withCreateContainerCmdModifier(cmd -> cmd.withEntrypoint("/bin/bash", "/scripts/start-connect.sh"))
            .withExposedPorts(8083)
            .waitingFor(Wait.forHttp("/connectors/rosterforge-events/status")
                    .forResponsePredicate(body -> body.contains("\"tasks\":[{\"id\":0,\"state\":\"RUNNING\""))
                    .withStartupTimeout(Duration.ofMinutes(2)));

    private static UUID storedBeforeTheRelay;
    private static RuntimeException relayFailure;

    @Autowired
    EventStore store;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    TransactionTemplate transactions;

    @BeforeAll
    static void createTopics() throws Exception {
        KAFKA.copyFileToContainer(MountableFile.forHostPath(Path.of("docker/kafka/create-topics.sh")), "/tmp/create-topics.sh");
        KAFKA.copyFileToContainer(MountableFile.forHostPath(Path.of("docker/kafka/topics")), "/tmp/topics");
        var result = KAFKA.execInContainer("sh", "-c", "BOOTSTRAP_SERVERS=kafka:19092 TOPICS_DIR=/tmp/topics sh /tmp/create-topics.sh");
        assertThat(result.getExitCode()).as(result.getStderr()).isZero();
    }

    // Needs the Spring context: Flyway creates the publication, and one event is stored before
    // the relay first starts, so the initial snapshot has something to send.
    // Started once; if that fails, every test fails at once instead of waiting again.
    @BeforeEach
    void startRelay() {
        if (relayFailure != null) {
            throw relayFailure;
        }
        if (storedBeforeTheRelay != null) {
            return;
        }
        jdbc.sql("ALTER ROLE debezium PASSWORD '" + DEBEZIUM_PASSWORD + "'").update();
        storedBeforeTheRelay = UUID.randomUUID();
        append(storedBeforeTheRelay, 0, 1);
        try {
            CONNECT.start();
        } catch (RuntimeException e) {
            relayFailure = e;
            throw e;
        }
    }

    @Test
    void anEventStoredBeforeTheRelayFirstStartedIsPublished() {
        assertThat(recordsFor(storedBeforeTheRelay, 1)).hasSize(1);
    }

    @Test
    void anAppendedEventArrivesWithItsKeyPayloadAndEnvelope() {
        UUID crew = UUID.randomUUID();
        UUID correlation = UUID.randomUUID();
        store.append(crew, CREW_MEMBER, ExpectedVersion.NONE, List.of(new NewEvent("DutyAssigned", "{\"n\":1}")),
                new EventMetadata(Actor.user("planner-1", "CREW_PLANNER"), OCCURRED_AT, correlation, null));

        ConsumerRecord<String, String> record = recordsFor(crew, 1).getFirst();
        Map<String, String> headers = headers(record);

        assertThat(record.key()).isEqualTo(crew.toString());
        assertThat(record.value()).isEqualTo("{\"n\": 1}"); // Postgres's jsonb text form
        assertThat(headers).containsEntry("eventType", "DutyAssigned")
                .containsEntry("version", "1")
                .containsEntry("actorType", "USER")
                .containsEntry("actorId", "planner-1")
                .containsEntry("actorRole", "CREW_PLANNER")
                .containsEntry("correlationId", correlation.toString())
                .containsEntry("causationId", null)
                .containsKey("id");
        assertThat(Instant.parse(headers.get("occurredAt"))).isEqualTo(OCCURRED_AT);

        // RS-5: the delay from storing to publishing is the record's timestamp minus createdAt.
        Instant createdAt = Instant.parse(headers.get("createdAt"));
        assertThat(Duration.between(createdAt, Instant.ofEpochMilli(record.timestamp())))
                .isBetween(Duration.ofSeconds(-1), TIMEOUT);
    }

    @Test
    void eventsAppendedWhileTheRelayIsStoppedArriveInOrderAfterItRestarts() throws Exception {
        UUID crew = UUID.randomUUID();
        // A stop signal to start-connect.sh (PID 1), as "podman stop" sends. Sent a second later
        // in the background, so this exec has returned before the container goes down.
        podman(() -> CONNECT.execInContainer("sh", "-c", "(sleep 1; kill -TERM 1) > /dev/null 2>&1 &"));
        awaitRelay(false);
        try {
            append(crew, 0, 1);
            append(crew, 1, 2);
            append(crew, 2, 3);
        } finally {
            podman(() -> CONNECT.getDockerClient().startContainerCmd(CONNECT.getContainerId()).exec());
        }
        awaitRelay(true);

        assertThat(recordsFor(crew, 3)).extracting(r -> headers(r).get("version")).containsExactly("1", "2", "3");
        var connectors = podman(() -> CONNECT.execInContainer("curl", "-fs", "http://localhost:8083/connectors"));
        assertThat(connectors.getStdout()).isEqualTo("[\"rosterforge-events\"]");
    }

    @Test
    void anAppendThatRollsBackIsNeverPublished() {
        UUID crew = UUID.randomUUID();
        transactions.executeWithoutResult(status -> {
            append(crew, 0, 99);
            status.setRollbackOnly();
        });
        append(crew, 0, 1);

        // Same crew member, so same partition: the committed event arrives after anything earlier.
        assertThat(recordsFor(crew, 1)).extracting(ConsumerRecord::value).containsExactly("{\"n\": 1}");
    }

    /**
     * TICKET-022 end to end: a duty event stored through the event store reaches the crew
     * roster view through Debezium, Kafka and the view updater, within the timeout.
     */
    @Test
    void aStoredDutyEventReachesTheCrewRosterView() throws Exception {
        UUID crew = UUID.randomUUID();
        UUID duty = UUID.randomUUID();
        CrewMemberEventSerializer serializer = new CrewMemberEventSerializer();
        DutyAssigned event = new DutyAssigned(duty, DutyKind.FLIGHT,
                Instant.parse("2026-12-10T06:00:00Z"), Instant.parse("2026-12-10T09:30:00Z"), DutyRole.CAPTAIN);

        store.append(crew, CREW_MEMBER, ExpectedVersion.NONE,
                List.of(new NewEvent(serializer.typeName(event), serializer.toPayload(event))),
                new EventMetadata(Actor.user("planner-1", "CREW_PLANNER"), OCCURRED_AT, UUID.randomUUID(), null));

        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        List<UUID> duties = List.of();
        while (duties.isEmpty() && System.nanoTime() < deadline) {
            duties = jdbc.sql("SELECT duty_id FROM read_model.crew_roster WHERE crew_member_id = :crew")
                    .param("crew", crew).query(UUID.class).list();
            if (duties.isEmpty()) {
                Thread.sleep(500);
            }
        }
        assertThat(duties).as("crew roster of %s within %s", crew, TIMEOUT).containsExactly(duty);
    }

    @Test
    void theSlotKeepsAdvancingWhenNoEventsAreWritten() throws Exception {
        jdbc.sql("CREATE TABLE IF NOT EXISTS public.wal_probe (at timestamptz)").update();
        jdbc.sql("INSERT INTO public.wal_probe VALUES (now())").update();
        String lsn = jdbc.sql("SELECT pg_current_wal_lsn()::text").query(String.class).single();

        // Heartbeats every 10 s plus offsets saved every 10 s: well within 60 s.
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        boolean confirmed = false;
        while (!confirmed && System.nanoTime() < deadline) {
            confirmed = jdbc.sql("""
                            SELECT confirmed_flush_lsn >= CAST(:lsn AS pg_lsn)
                            FROM pg_replication_slots WHERE slot_name = 'rosterforge_events'
                            """)
                    .param("lsn", lsn).query(Boolean.class).single();
            if (!confirmed) {
                Thread.sleep(1000);
            }
        }
        assertThat(confirmed).as("slot confirmed past %s within %s", lsn, TIMEOUT).isTrue();
    }

    /** Waits until Connect has stopped, or until it runs again with the connector's task RUNNING. */
    private static void awaitRelay(boolean running) throws Exception {
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        while (System.nanoTime() < deadline) {
            boolean up = Boolean.TRUE.equals(podman(() -> CONNECT.getDockerClient().inspectContainerCmd(CONNECT.getContainerId())
                    .exec().getState().getRunning()));
            if (!running && !up) {
                return;
            }
            if (running && up && podman(() -> CONNECT.execInContainer("curl", "-fs", "http://localhost:8083/connectors/rosterforge-events/status"))
                    .getStdout().contains("\"tasks\":[{\"id\":0,\"state\":\"RUNNING\"")) {
                return;
            }
            Thread.sleep(1000);
        }
        throw new AssertionError("Connect did not " + (running ? "start" : "stop") + " within " + TIMEOUT);
    }

    /**
     * Podman's Windows pipe closes idle connections, and the Docker client's first call after a
     * pause can land on one that is already closed. Retrying once gets a fresh connection.
     */
    private static <T> T podman(java.util.concurrent.Callable<T> call) throws Exception {
        try {
            return call.call();
        } catch (RuntimeException e) {
            // docker-java shades the HTTP client, so match the exception by name.
            if (!String.valueOf(e.getMessage()).contains("NoHttpResponseException")) {
                throw e;
            }
            return call.call();
        }
    }

    private void append(UUID crew, long expectedVersion, int n) {
        store.append(crew, CREW_MEMBER, expectedVersion, List.of(new NewEvent("DutyAssigned", "{\"n\":" + n + "}")),
                new EventMetadata(Actor.system("test"), OCCURRED_AT, UUID.randomUUID(), null));
    }

    /** Reads the topic from the start until {@code count} records with this crew member's key arrived. */
    private static List<ConsumerRecord<String, String>> recordsFor(UUID crew, int count) {
        Predicate<ConsumerRecord<String, String>> mine = r -> crew.toString().equals(r.key());
        List<ConsumerRecord<String, String>> found = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class))) {
            consumer.subscribe(List.of(TOPIC));
            long deadline = System.nanoTime() + TIMEOUT.toNanos();
            while (found.size() < count && System.nanoTime() < deadline) {
                consumer.poll(Duration.ofMillis(500)).forEach(r -> {
                    if (mine.test(r)) {
                        found.add(r);
                    }
                });
            }
        }
        assertThat(found).as("records for %s", crew).hasSizeGreaterThanOrEqualTo(count);
        return found;
    }

    private static Map<String, String> headers(ConsumerRecord<String, String> record) {
        Map<String, String> headers = new java.util.HashMap<>();
        for (Header header : record.headers()) {
            headers.put(header.key(), header.value() == null ? null : new String(header.value(), StandardCharsets.UTF_8));
        }
        return headers;
    }

    private static Map<String, String> envFile(String path) {
        try {
            return Files.readAllLines(Path.of(path)).stream()
                    .map(String::strip)
                    .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                    .collect(Collectors.toMap(
                            line -> line.substring(0, line.indexOf('=')),
                            line -> line.substring(line.indexOf('=') + 1)));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
