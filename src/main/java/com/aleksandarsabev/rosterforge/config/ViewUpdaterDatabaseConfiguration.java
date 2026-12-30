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
 * The view updater's own pool and transactions, as rosterforge_view_updater (ADR-0004 §5).
 * Inject with {@code @Qualifier(VIEW_UPDATER)}; a plain {@code @Transactional} uses the main pool.
 */
@Configuration(proxyBeanMethods = false)
public class ViewUpdaterDatabaseConfiguration {

    public static final String VIEW_UPDATER = "viewUpdater";
    public static final String VIEW_UPDATER_TRANSACTIONS = "viewUpdaterTransactionManager";

    @Bean(defaultCandidate = false)
    @Qualifier(VIEW_UPDATER)
    @ConfigurationProperties("rosterforge.datasource.view-updater")
    HikariDataSource viewUpdaterDataSource() {
        return DataSourceBuilder.create().type(HikariDataSource.class).build();
    }

    @Bean(defaultCandidate = false)
    @Qualifier(VIEW_UPDATER)
    JdbcClient viewUpdaterJdbcClient(@Qualifier(VIEW_UPDATER) HikariDataSource dataSource) {
        return JdbcClient.create(dataSource);
    }

    @Bean(name = VIEW_UPDATER_TRANSACTIONS, defaultCandidate = false)
    DataSourceTransactionManager viewUpdaterTransactionManager(@Qualifier(VIEW_UPDATER) HikariDataSource dataSource) {
        return new DataSourceTransactionManager(dataSource);
    }
}
