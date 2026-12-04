package com.aleksandarsabev.rosterforge.eventstore;

import static com.aleksandarsabev.rosterforge.eventstore.EventStoreTests.CREW_MEMBER;
import static com.aleksandarsabev.rosterforge.eventstore.EventStoreTests.event;
import static com.aleksandarsabev.rosterforge.eventstore.EventStoreTests.metadata;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.aleksandarsabev.rosterforge.TestcontainersConfiguration;
import com.aleksandarsabev.rosterforge.eventstore.exception.ConcurrencyConflictException;

/**
 * Two appends race for the same version and exactly one may win. A latch releases both threads
 * at once, and 50 rounds make a missed collision show up. Don't make this @Transactional: each
 * thread needs its own real transaction. If it's ever flaky, that's a real bug, not noise.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class EventStoreConcurrencyTests {

    @Autowired
    EventStore store;

    @Autowired
    JdbcClient jdbc;

    ExecutorService threads;

    @BeforeAll
    void startThreads() {
        threads = Executors.newFixedThreadPool(2);
    }

    @AfterAll
    void stopThreads() {
        threads.shutdownNow();
    }

    @RepeatedTest(50)
    void exactlyOneOfTwoRacingAppendsWins() throws Exception {
        UUID crew = UUID.randomUUID();
        store.append(crew, CREW_MEMBER, ExpectedVersion.NONE, List.of(event("DutyAssigned", 1)), metadata());

        CountDownLatch start = new CountDownLatch(1);
        Callable<Long> appendAtVersionOne = () -> {
            start.await();
            return store.append(crew, CREW_MEMBER, 1, List.of(event("DutyAssigned", 2)), metadata());
        };
        Future<Long> first = threads.submit(appendAtVersionOne);
        Future<Long> second = threads.submit(appendAtVersionOne);
        start.countDown();

        List<Long> wins = new ArrayList<>();
        List<Throwable> failures = new ArrayList<>();
        for (Future<Long> result : List.of(first, second)) {
            try {
                wins.add(result.get(10, TimeUnit.SECONDS));
            } catch (ExecutionException e) {
                failures.add(e.getCause());
            }
        }

        assertThat(wins).containsExactly(2L);
        assertThat(failures).singleElement().isInstanceOf(ConcurrencyConflictException.class);
        assertThat(jdbc.sql("SELECT version FROM event_store.events WHERE aggregate_id = ? ORDER BY version")
                .param(crew).query(Long.class).list())
                .containsExactly(1L, 2L);
    }
}
