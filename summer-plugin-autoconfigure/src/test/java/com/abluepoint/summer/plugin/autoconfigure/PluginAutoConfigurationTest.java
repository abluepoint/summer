package com.abluepoint.summer.plugin.autoconfigure;

import com.abluepoint.summer.plugin.api.PluginRuntime;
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

    @Test void createsAndDisposesOneNode(@TempDir Path root) {
        runner.withPropertyValues("summer.plugin.enabled=true", "summer.plugin.store=" + root,
                "summer.plugin.work-directory=" + root.resolve("work")).run(context -> {
            assertThat(context.getBean(PluginRuntime.class).installedBundles()).isEmpty();
            assertThat(System.getProperty("karaf.home")).isNotNull();
        });
        assertThat(System.getProperty("karaf.home")).isNull();
    }
}
