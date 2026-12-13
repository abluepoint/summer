package com.abluepoint.summer.cache.autoconfigure;

import com.abluepoint.summer.cache.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.*;

class SummerCacheAutoConfigurationTest {
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(SummerCacheAutoConfiguration.class))
            .withUserConfiguration(Services.class);

    @Configuration(proxyBeanMethods = false)
    static class Services {
        @Bean Catalog catalog() { return new Catalog(); }
        @Bean DataSourceTransactionManager transactions() {
            return new DataSourceTransactionManager(new DriverManagerDataSource("jdbc:h2:mem:advice","sa",""));
        }
    }

    static class Catalog {
        private int loads;
        @SummerCacheable(name="names",key="#code")
        public String lookup(String code) { return code + (++loads); }
        @SummerCacheEvict(name="names",key="#code")
        public void update(String code) {}
    }

    @Test void optInDoesNotRequireRedisForLocalMode() {
        context.run(app -> assertThat(app).doesNotHaveBean(SummerCache.class));
        context.withPropertyValues("summer.cache.enabled=true","summer.cache.regions.names.scope=global")
                .run(app -> {
                    assertThat(app).hasSingleBean(SummerCache.class);
                    var catalog = app.getBean(Catalog.class);
                    assertThat(catalog.lookup("a")).isEqualTo("a1");
                    assertThat(catalog.lookup("b")).isEqualTo("b2");
                    var tx = new TransactionTemplate(app.getBean(DataSourceTransactionManager.class));
                    tx.executeWithoutResult(status -> {
                        catalog.update("a");
                        status.setRollbackOnly();
                    });
                    assertThat(catalog.lookup("a")).isEqualTo("a1");
                    catalog.update("a");
                    assertThat(catalog.lookup("a")).isEqualTo("a3");
                    assertThat(catalog.lookup("b")).isEqualTo("b2");
                });
    }

    @Test void missingTrustedScopeCannotFallbackToGlobal() {
        context.withPropertyValues("summer.cache.enabled=true","summer.cache.regions.names.scope=tenant")
                .run(app -> assertThatThrownBy(()->app.getBean(Catalog.class).lookup("x"))
                        .isInstanceOf(IllegalArgumentException.class));
    }
}
