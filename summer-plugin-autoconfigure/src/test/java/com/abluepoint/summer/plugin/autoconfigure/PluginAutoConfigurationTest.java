package com.abluepoint.summer.plugin.autoconfigure;

import com.abluepoint.summer.plugin.api.PluginRuntime;
import com.abluepoint.summer.plugin.spring.api.PluginDatabase;
import com.abluepoint.summer.plugin.spring.api.SpringPluginFactory;
import com.abluepoint.summer.plugin.spring.api.PluginDatabaseProvider;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class PluginAutoConfigurationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(PluginAutoConfiguration.class));

    @Test void optInOnly() {
        runner.run(context -> assertThat(context).doesNotHaveBean(PluginRuntime.class));
    }

    @Test void readsLiveDatabaseBindingsFromTheHost(@TempDir Path root) {
        var binding = new AtomicReference<PluginDatabase>();
        runner.withBean(PluginDatabaseProvider.class, () -> id -> binding.get())
                .withPropertyValues("summer.plugin.enabled=true", "summer.plugin.store=" + root,
                        "summer.plugin.work-directory=" + root.resolve("work"))
                .run(context -> {
                    var factory = context.getBean(SpringPluginFactory.class);
                    assertThat(factory.databaseMode("ledger")).isEmpty();
                    binding.set(new PluginDatabase(org.mockito.Mockito.mock(javax.sql.DataSource.class), null,
                            new PluginDatabase.Namespace(PluginDatabase.Mode.SCHEMA, null, "ledger_db", false)));
                    assertThat(factory.databaseMode("ledger")).contains(PluginDatabase.Mode.SCHEMA);
                    binding.set(null);
                    assertThat(factory.databaseMode("ledger")).isEmpty();
                });
    }

    @Test void createsAndDisposesOneNode(@TempDir Path root) {
        runner.withPropertyValues("summer.plugin.enabled=true", "summer.plugin.store=" + root,
                "summer.plugin.work-directory=" + root.resolve("work")).run(context -> {
            assertThat(context.getBean(PluginRuntime.class).installedBundles()).isEmpty();
            assertThat(System.getProperty("karaf.home")).isNotNull();
        });
        assertThat(System.getProperty("karaf.home")).isNull();
    }
}
