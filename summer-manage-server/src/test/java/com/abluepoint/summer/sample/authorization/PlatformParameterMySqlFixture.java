package com.abluepoint.summer.sample.authorization;

import com.abluepoint.summer.sample.authorization.infrastructure.permission.ManagedInterfaceResources;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import static org.assertj.core.api.Assertions.assertThat;

/** Give the MySQL HTTP actor the current platform grants, independently of legacy token claims. */
abstract class PlatformParameterMySqlFixture {
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    @Autowired ManagedInterfaceResources interfaces;
    private BusinessManagedAuthorizationTestFixture grants;

    @BeforeEach
    void grantParameterAccess() {
        assertThat(jdbc.queryForList(
                "select version from flyway_schema_history where success=1 order by installed_rank", String.class))
                .startsWith("1.0.1").contains("1.0.19");
        grants = new BusinessManagedAuthorizationTestFixture(jdbc, transactions, interfaces);
        grants.interfaces("PLATFORM:platform", "mysql-user", Set.of("system-parameters"));
        for (String action : Set.of("create", "read"))
            grants.data("platform", "mysql-user", "system-parameters", action, "TENANT_ALL");
    }

    @AfterEach
    void releaseParameterAccess() {
        if (grants != null) grants.close();
    }
}
