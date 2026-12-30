package com.abluepoint.summer.plugin.spring.api;

import com.abluepoint.summer.plugin.api.PluginApplication;
import com.abluepoint.summer.plugin.api.PluginSnapshot;
import com.abluepoint.summer.plugin.spring.internal.SpringBundle;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.Set;
import java.util.Map;

/** Only explicitly bound applications receive a scoped JDBC facade. The host context stays private. */
public final class SpringPluginFactory implements PluginApplication.Factory {
    public static final String TYPE = "spring-mvc";
    private static final Set<String> IMPORTS = Set.of(
            "org.springframework.stereotype", "org.springframework.beans.factory.annotation",
            "org.springframework.web.bind.annotation", "org.springframework.transaction.annotation",
            "com.abluepoint.summer.mvc.annotation", "com.abluepoint.summer.mvc.validate",
            "com.abluepoint.summer.mvc.request", "jakarta.annotation",
            // Spring generates class-based transaction proxies in the bundle's own class loader.
            "org.springframework.aop", "org.springframework.aop.framework", "org.springframework.core",
            "org.springframework.cglib.core", "org.springframework.cglib.proxy", "org.aopalliance.aop",
            "org.aopalliance.intercept");
    private static final Set<String> JDBC_IMPORTS = Set.of("javax.sql", "org.springframework.jdbc.core",
            "org.springframework.jdbc.core.namedparam", "org.springframework.jdbc.core.simple", "org.springframework.dao");
    private final PlatformTransactionManager transactions;
    private final PluginDatabaseProvider databases;

    public SpringPluginFactory(PlatformTransactionManager transactions) {
        this(transactions, Map.of());
    }

    public SpringPluginFactory(PlatformTransactionManager transactions, Map<String, PluginDatabase> databases) {
        this.transactions = transactions;
        var immutable = Map.copyOf(databases);
        PluginDatabase.validate(immutable);
        this.databases = immutable::get;
    }

    public SpringPluginFactory(PlatformTransactionManager transactions, PluginDatabaseProvider databases) {
        this.transactions = transactions;
        this.databases = java.util.Objects.requireNonNull(databases);
    }

    @Override public String type() { return TYPE; }
    public java.util.Optional<PluginDatabase.Mode> databaseMode(String pluginId) {
        return databases.mode(pluginId);
    }

    @Override public Set<String> imports() { return packages(true); }

    private static Set<String> packages(boolean jdbc) {
        var result = new java.util.TreeSet<>(IMPORTS);
        if (jdbc) result.addAll(JDBC_IMPORTS);
        return result;
    }

    public static String bundleImports() {
        return bundleImports(false);
    }

    public static String bundleImports(boolean jdbc) {
        return "com.abluepoint.summer.plugin.spi;version=\"[1,2)\"," +
                String.join(",", packages(jdbc));
    }

    @Override public PluginApplication open(ClassLoader loader, PluginSnapshot descriptor) {
        var database = descriptor.dataResources().isEmpty() ? null : databases.find(descriptor.pluginId());
        return new SpringBundle(loader, descriptor, transactions, database);
    }
}
