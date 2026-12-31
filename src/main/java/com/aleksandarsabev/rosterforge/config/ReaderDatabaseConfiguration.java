package com.aleksandarsabev.rosterforge.config;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.jdbc.DataSourceBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

import com.zaxxer.hikari.HikariDataSource;

/**
 * The queries' own read-only pool and transactions, as rosterforge_reader (ADR-0004 §5).
 * Inject with {@code @Qualifier(READER)}; a plain {@code @Transactional} uses the main pool.
 */
@Configuration(proxyBeanMethods = false)
public class ReaderDatabaseConfiguration {

    public static final String READER = "reader";
    public static final String READER_TRANSACTIONS = "readerTransactionManager";

    @Bean(defaultCandidate = false)
    @Qualifier(READER)
    @ConfigurationProperties("rosterforge.datasource.reader")
    HikariDataSource readerDataSource() {
        return DataSourceBuilder.create().type(HikariDataSource.class).build();
    }

    @Bean(defaultCandidate = false)
    @Qualifier(READER)
    JdbcClient readerJdbcClient(@Qualifier(READER) HikariDataSource dataSource) {
        return JdbcClient.create(dataSource);
    }

    @Bean(name = READER_TRANSACTIONS, defaultCandidate = false)
    DataSourceTransactionManager readerTransactionManager(@Qualifier(READER) HikariDataSource dataSource) {
        return new DataSourceTransactionManager(dataSource);
    }
}
