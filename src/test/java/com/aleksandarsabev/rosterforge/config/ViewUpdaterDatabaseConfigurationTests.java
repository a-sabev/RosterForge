package com.aleksandarsabev.rosterforge.config;

import static com.aleksandarsabev.rosterforge.config.ViewUpdaterDatabaseConfiguration.VIEW_UPDATER;
import static com.aleksandarsabev.rosterforge.config.ViewUpdaterDatabaseConfiguration.VIEW_UPDATER_TRANSACTIONS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.aleksandarsabev.rosterforge.TestcontainersConfiguration;

/** The view updaters' pool is wired as ADR-0004 §5 says; no view updater logic is tested here. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class ViewUpdaterDatabaseConfigurationTests {

    @Autowired
    @Qualifier(VIEW_UPDATER)
    JdbcClient viewUpdater;

    @Autowired
    @Qualifier(VIEW_UPDATER_TRANSACTIONS)
    PlatformTransactionManager viewUpdaterTransactions;

    /** The main pool, unchanged: the injected default is still not the view updater's. */
    @Autowired
    JdbcClient main;

    @Test
    void thePoolLogsInAsTheViewUpdaterRole() {
        assertThat(viewUpdater.sql("SELECT current_user").query(String.class).single())
                .isEqualTo("rosterforge_view_updater");
        assertThat(main.sql("SELECT current_user").query(String.class).single())
                .isNotEqualTo("rosterforge_view_updater");
    }

    /** A rolled-back transaction leaves neither the row nor the progress: they commit together. */
    @Test
    void itsTransactionManagerCoversTheViewRowAndItsProgress() {
        UUID crew = UUID.randomUUID();

        new TransactionTemplate(viewUpdaterTransactions).executeWithoutResult(status -> {
            viewUpdater.sql("""
                    INSERT INTO read_model.crew_roster
                        (crew_member_id, duty_id, kind, role, starts_at, ends_at, assigned_at)
                    VALUES (:crew, gen_random_uuid(), 'FLIGHT', 'CAPTAIN', now(), now() + interval '2 hours', now())
                    """).param("crew", crew).update();
            viewUpdater.sql("""
                    INSERT INTO read_model.crew_roster_progress (crew_member_id, last_applied_version, last_applied_created_at)
                    VALUES (:crew, 1, now())
                    """).param("crew", crew).update();
            status.setRollbackOnly();
        });

        assertThat(main.sql("SELECT count(*) FROM read_model.crew_roster WHERE crew_member_id = :crew")
                .param("crew", crew).query(Long.class).single()).isZero();
        assertThat(main.sql("SELECT count(*) FROM read_model.crew_roster_progress WHERE crew_member_id = :crew")
                .param("crew", crew).query(Long.class).single()).isZero();
    }

    @Test
    void itCanReadTheEventTableForGapFilling() {
        assertThat(viewUpdater.sql("SELECT count(*) FROM event_store.events").query(Long.class).single())
                .isNotNegative();
    }

    @Test
    void itCannotEmptyAViewOrWriteEvents() {
        assertThatThrownBy(() -> viewUpdater.sql("TRUNCATE read_model.crew_roster").update())
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> viewUpdater.sql("DELETE FROM event_store.events").update())
                .isInstanceOf(DataAccessException.class);
    }
}
