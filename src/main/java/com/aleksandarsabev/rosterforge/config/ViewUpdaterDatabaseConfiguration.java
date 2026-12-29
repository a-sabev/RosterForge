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
 * The view updaters' own connection pool, logged in as {@code rosterforge_view_updater}
 * (ADR-0004 §5): it may read the event table and change rows in {@code read_model}, nothing
 * else. Credentials come from Vault ({@code rosterforge.datasource.view-updater.*}).
 *
 * <p>Every bean here is {@code defaultCandidate = false}: it is injected only where it is
 * asked for with {@link #VIEW_UPDATER}, and Spring Boot keeps creating the app's main
 * datasource, {@code JdbcClient} and transaction manager (the event writer's) as before.
 *
 * <p>Use it as:
 * <pre>
 * MyViewUpdater(&#64;Qualifier(ViewUpdaterDatabaseConfiguration.VIEW_UPDATER) JdbcClient jdbc)
 *
 * &#64;Transactional(ViewUpdaterDatabaseConfiguration.VIEW_UPDATER_TRANSACTIONS)
 * </pre>
 * A plain {@code @Transactional} would run on the main pool's transaction manager, so the
 * view updater's statements would not be part of it.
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
