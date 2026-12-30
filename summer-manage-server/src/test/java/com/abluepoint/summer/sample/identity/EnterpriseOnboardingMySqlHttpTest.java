package com.abluepoint.summer.sample.identity;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import com.abluepoint.summer.sample.testsupport.NativeDatabaseEvidence;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Exercises V36 -> V37 on real MySQL, then the same real login and HTTP onboarding seam. */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=none",
        "summer.security.storage.keys=memory", "summer.sample.cache.enabled=false", "summer.sample.resilience.enabled=false"})
@NativeDatabaseEvidence.LocalMySql
@EnabledIfEnvironmentVariable(named = "T19_MYSQL_PASSWORD", matches = ".+")
class EnterpriseOnboardingMySqlHttpTest extends EnterpriseOnboardingHttpTest {
    private static final String SCHEMA =NativeDatabaseEvidence.claim(EnterpriseOnboardingMySqlHttpTest.class,  "summer_identity_upgrade_" + UUID.randomUUID().toString().replace("-", ""));
    private static final String URL = "jdbc:mysql://127.0.0.1:3306/";
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) throws SQLException {
        NativeDatabaseEvidence.createLocal(EnterpriseOnboardingMySqlHttpTest.class, SCHEMA);
        org.flywaydb.core.Flyway.configure().dataSource(URL + SCHEMA, "root", System.getenv("T19_MYSQL_PASSWORD"))
                .locations("classpath:db/fixtures/mysql").target("36").load().migrate();
        NativeDatabaseEvidence.baselineLegacyFixture(SCHEMA);
        registry.add("spring.flyway.locations", () -> "classpath:db/migration/mysql");
        registry.add("spring.datasource.url", () -> URL + SCHEMA);
        registry.add("spring.datasource.username", () -> "root");
        registry.add("spring.datasource.password", () -> System.getenv("T19_MYSQL_PASSWORD"));
        registry.add("spring.datasource.driver-class-name", () -> "com.mysql.cj.jdbc.Driver");
    }
}
