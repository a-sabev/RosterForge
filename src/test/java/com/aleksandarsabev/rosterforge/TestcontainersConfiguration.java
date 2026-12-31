package com.aleksandarsabev.rosterforge;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    // The JVM image, same as docker/compose.yaml. The GraalVM kafka-native image segfaults
    // on some CI runner CPUs, which made the build fail depending on the machine.
    @Bean
    @ServiceConnection
    KafkaContainer kafkaContainer() {
        return new KafkaContainer(DockerImageName.parse("apache/kafka:4.0.0"));
    }

    @Bean
    @ServiceConnection
    PostgreSQLContainer<?> postgresContainer() {
        return new PostgreSQLContainer<>(DockerImageName.parse("postgres:16"))
                .withEnv("POSTGRES_HOST_AUTH_METHOD", "trust")
                .withInitScript("db/test-roles.sql");
    }

    @Bean
    DynamicPropertyRegistrar appRoleDataSources(PostgreSQLContainer<?> postgres) {
        return registry -> registerAppRoleDataSources(registry, postgres);
    }

    /*
     * The debezium and app roles are created outside migrations (V5 and V7 grant to them), as
     * in compose; see db/test-roles.sql. POSTGRES_HOST_AUTH_METHOD=trust lets tests log in as an
     * app role without a password, so a missing grant fails a test. The container is throwaway
     * and reachable only on a random local port. The main pool stays the container's superuser
     * (via @ServiceConnection), which tests use to set up and inspect data.
     */

    /** Points the app-role pools at the test database. */
    public static void registerAppRoleDataSources(DynamicPropertyRegistry registry, PostgreSQLContainer<?> postgres) {
        registry.add("rosterforge.datasource.view-updater.jdbc-url", postgres::getJdbcUrl);
        registry.add("rosterforge.datasource.view-updater.username", () -> "rosterforge_view_updater");
        registry.add("rosterforge.datasource.reader.jdbc-url", postgres::getJdbcUrl);
        registry.add("rosterforge.datasource.reader.username", () -> "rosterforge_reader");
    }
}
