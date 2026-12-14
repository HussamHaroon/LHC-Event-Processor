package com.hussam.lhc.api.config;

import com.hussam.lhc.database.DatabaseManager;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * Provides the DatabaseManager bean for the REST application.
 * <p>
 * The connection settings come from the spring.datasource properties, which read
 * their values from environment variables. The connection pool is shut down when
 * the application context closes. In the test profile the in-memory test database
 * takes over, so this configuration is not active there.
 * </p>
 */
@Configuration
@Profile("!test")
public class DatabaseConfig {

    /**
     * Creates the DatabaseManager for the configured database.
     *
     * @param jdbcUrl the JDBC URL of the database
     * @param jdbcUser the database user
     * @param jdbcPassword the database password
     * @return a DatabaseManager with an initialized connection pool and schema
     */
    @Bean(destroyMethod = "shutdown")
    public DatabaseManager databaseManager(
            @Value("${spring.datasource.url}") String jdbcUrl,
            @Value("${spring.datasource.username}") String jdbcUser,
            @Value("${spring.datasource.password}") String jdbcPassword) {
        return new DatabaseManager(jdbcUrl, jdbcUser, jdbcPassword);
    }
}
