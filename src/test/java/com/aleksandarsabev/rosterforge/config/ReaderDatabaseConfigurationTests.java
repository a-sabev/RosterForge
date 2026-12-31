package com.aleksandarsabev.rosterforge.config;

import static com.aleksandarsabev.rosterforge.config.ReaderDatabaseConfiguration.READER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.aleksandarsabev.rosterforge.TestcontainersConfiguration;

/**
 * The queries' pool is wired as ADR-0004 §5 says. Queries run on it, so a query that reads
 * the event table fails with "permission denied" (TICKET-025).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class ReaderDatabaseConfigurationTests {

    @Autowired
    @Qualifier(READER)
    JdbcClient reader;

    /** The main pool, unchanged: the injected default is still not the reader's. */
    @Autowired
    JdbcClient main;

    @Test
    void thePoolLogsInAsTheReaderRole() {
        assertThat(reader.sql("SELECT current_user").query(String.class).single())
                .isEqualTo("rosterforge_reader");
        assertThat(main.sql("SELECT current_user").query(String.class).single())
                .isNotEqualTo("rosterforge_reader");
    }

    @Test
    void itCanReadTheViews() {
        assertThat(reader.sql("SELECT count(*) FROM read_model.crew_roster").query(Long.class).single())
                .isNotNegative();
        assertThat(reader.sql("SELECT count(*) FROM read_model.crew_roster_progress").query(Long.class).single())
                .isNotNegative();
    }

    @Test
    void itCannotReadTheEventTable() {
        assertThatThrownBy(() -> reader.sql("SELECT count(*) FROM event_store.events").query(Long.class).single())
                .isInstanceOf(DataAccessException.class)
                .rootCause().hasMessageContaining("permission denied");
    }

    @Test
    void itCannotWriteAView() {
        assertThatThrownBy(() -> reader.sql("DELETE FROM read_model.crew_roster").update())
                .isInstanceOf(DataAccessException.class);
    }

    /** Read-only even outside a transaction, not only through the role's grants. */
    @Test
    void itsConnectionsAreReadOnly() {
        assertThat(reader.sql("SHOW transaction_read_only").query(String.class).single()).isEqualTo("on");
    }
}
