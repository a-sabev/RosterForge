package com.aleksandarsabev.rosterforge.crew.view;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

import com.aleksandarsabev.rosterforge.crew.persistence.exception.UnknownEventTypeException;
import com.aleksandarsabev.rosterforge.crew.view.exception.GapNotFillableException;
import com.aleksandarsabev.rosterforge.crew.view.exception.MalformedRecordException;

import tools.jackson.core.JacksonException;

/**
 * What happens when the crew roster listener throws (TICKET-022): the record is tried again
 * three times, one second apart, then {@link CrewRosterBlocker} blocks its crew member. Spring
 * Boot attaches this error handler to the listener containers.
 *
 * <p>This bean applies to every listener in the app. With a second view (TICKET-029), each
 * view needs its own blocker, and the error handler has to be set per listener.
 */
@Configuration(proxyBeanMethods = false)
public class CrewRosterErrorHandling {

    private static final long RETRY_INTERVAL_MS = 1_000;
    private static final long RETRIES = 3;

    @Bean
    DefaultErrorHandler kafkaErrorHandler(CrewRosterBlocker blocker) {
        DefaultErrorHandler handler = new DefaultErrorHandler(blocker, new FixedBackOff(RETRY_INTERVAL_MS, RETRIES));
        // The same record fails the same way every time: go straight to the blocker.
        handler.addNotRetryableExceptions(
                MalformedRecordException.class,  // a key or header can't be read
                UnknownEventTypeException.class, // no Java type for the stored event type
                JacksonException.class,          // the payload isn't valid for its event type
                GapNotFillableException.class);  // the event store can't supply a gap's versions
        // Each failed attempt is a warning; the blocker logs the final error once.
        handler.setLogLevel(KafkaException.Level.WARN);
        return handler;
    }
}
