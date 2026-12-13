package com.abluepoint.summer.sample.authorization;

import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {"spring.datasource.hikari.maximum-pool-size=4",
        "spring.datasource.hikari.connection-timeout=2000", "summer.sample.authorization-events.scheduling-enabled=false"})
@AutoConfigureMockMvc
@Import(CurrentManagedAuthorizationTestFixture.class)
@DirtiesContext
class AuthorizationPoolTest {
    @Autowired PlatformTransactionManager transactions;
    @Autowired AuthorizationDomainVersions versions;
    @Autowired JdbcTemplate jdbc;
    @Autowired CurrentManagedAuthorizationTestFixture fixture;
    @Autowired MockMvc mvc;

    @Test
    void everyConnectionCanEvaluatePlatformModeInsideTheNavigationRead() throws Exception {
        var read = new TransactionTemplate(transactions);
        read.setReadOnly(true);
        read.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        var full = new CyclicBarrier(4);
        try (var workers = Executors.newFixedThreadPool(4)) {
            var results = IntStream.range(0, 4).mapToObj(i -> workers.submit(() -> read.execute(tx -> {
                jdbc.queryForObject("select 1", Integer.class);
                try {
                    full.await(5, TimeUnit.SECONDS);
                } catch (Exception failure) {
                    throw new AssertionError(failure);
                }
                return versions.managed(Domain.platform());
            }))).toList();
            for (var result : results) assertThat(result.get(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void aWriteTransactionCannotAuthorizeAgainstItsUncommittedMode() {
        var write = new TransactionTemplate(transactions);
        write.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        write.executeWithoutResult(tx -> {
            tx.setRollbackOnly();
            assertThat(jdbc.update("update summer_authorization_domain set engine_mode='LEGACY' where domain_key=?",
                    Domain.platform().key())).isOne();
            assertThat(versions.managed(Domain.platform())).isTrue();
        });
    }

    @Test
    void concurrentRuntimeReadsFinishAndStillRequireTheGrant() throws Exception {
        String path = "/api/v1/enterprises/{enterpriseId}/runtime-connections";
        var tenant = Domain.enterprise("ent-acme");
        fixture.grantHandlers(tenant, "reader", (handler, route, method) -> route.equals(path) && method.equals("GET"));
        fixture.activeUser(tenant, "unassigned");
        var start = new CyclicBarrier(8);
        try (var workers = Executors.newFixedThreadPool(8)) {
            var results = IntStream.range(0, 8).mapToObj(i -> workers.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return mvc.perform(get(path, tenant.id()).with(user("reader"))).andReturn().getResponse().getStatus();
            })).toList();
            for (var result : results) assertThat(result.get(10, TimeUnit.SECONDS)).isEqualTo(200);
        }
        mvc.perform(get(path, tenant.id()).with(user("unassigned"))).andExpect(status().isForbidden());
    }
}
