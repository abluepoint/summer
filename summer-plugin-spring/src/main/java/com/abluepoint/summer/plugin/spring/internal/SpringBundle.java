package com.abluepoint.summer.plugin.spring.internal;

import com.abluepoint.summer.mvc.request.RequestIdAccessor;
import com.abluepoint.summer.plugin.api.PluginApplication;
import com.abluepoint.summer.plugin.api.PluginInvocation;
import com.abluepoint.summer.plugin.api.PluginSnapshot;
import com.abluepoint.summer.plugin.spring.api.PluginDatabase;
import com.abluepoint.summer.plugin.spring.internal.data.PluginDataSource;
import com.abluepoint.summer.plugin.spi.PluginAccess;
import com.abluepoint.summer.plugin.spi.PublishedConfiguration;
import com.abluepoint.summer.plugin.spi.PluginTask;
import com.abluepoint.summer.plugin.spi.PluginRequest;
import org.springframework.aop.framework.autoproxy.DefaultAdvisorAutoProxyCreator;
import org.springframework.beans.CachedIntrospectionResults;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.BeanFactoryTransactionAttributeSourceAdvisor;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.web.method.support.InvocableHandlerMethod;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.type.TypeFactory;

import java.lang.reflect.Modifier;
import java.util.*;

/** One context per prepared main bundle. No parent and no handler registrations in the host context. */
public final class SpringBundle implements PluginApplication {
    private final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
    private final JsonMapper json;
    private final PluginDataSource dataSource;
    private final Map<String, PluginTask> tasks = new HashMap<>();
    private final Map<String, Endpoint> endpoints = new HashMap<>();
    private final Map<String, String> identities = new TreeMap<>();
    private final ThreadLocal<Invocation> current = new ThreadLocal<>();
    private record Invocation(PluginRequest request, PluginAccess access) {}
    private final TransactionTemplate hostReads;

    public SpringBundle(ClassLoader loader, PluginSnapshot descriptor, PlatformTransactionManager transactions,
                        PluginDatabase database) {
        context.setClassLoader(loader);
        context.setId("summer-plugin-" + descriptor.pluginId());
        context.setAllowBeanDefinitionOverriding(false);
        var sources = context.getEnvironment().getPropertySources();
        sources.remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        json = JsonMapper.builder().typeFactory(TypeFactory.createDefaultInstance().withClassLoader(loader))
                .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();
        try {
            var doc = json.readTree(descriptor.declaration());
            var components = new ArrayList<Class<?>>();
            for (var name : doc.path("components")) {
                Class<?> type = loader.loadClass(name.asString());
                if (type.getClassLoader() != loader || !ControllerMappings.component(type) || components.contains(type))
                    throw new IllegalArgumentException("Invalid Spring plugin component");
                components.add(type);
            }
            var routes = new ControllerMappings().routes(components, !descriptor.tasks().isEmpty());
            if (!doc.path("extensions").path("summer.http.endpoint@1").equals(
                    json.valueToTree(routes.stream().map(ControllerMappings.Route::declaration).toList())))
                throw new IllegalArgumentException("Spring mappings differ from the reviewed declaration");

            var beans = context.getBeanFactory();
            beans.registerSingleton("pluginRequestId", (RequestIdAccessor) () -> invocation().request().requestId());
            beans.registerSingleton("pluginAccess", new PluginAccess() {
                @Override public Map<String, ?> read(String id) { return invocation().access().read(id); }
                @Override public PublishedConfiguration configuration() { return invocation().access().configuration(); }
                @Override public void requireActive() { invocation().access().requireActive(); }
            });
            if (!descriptor.configurationReads().isEmpty()) {
                beans.registerSingleton("publishedConfiguration", new PublishedConfiguration() {
                    @Override public List<Option> dictionary(String code) {
                        return invocation().access().configuration().dictionary(code);
                    }
                    @Override public int integer(String key) {
                        return invocation().access().configuration().integer(key);
                    }
                });
            }
            if (descriptor.dataResources().isEmpty()) {
                dataSource = null;
                hostReads = null;
            } else {
                if (database == null) throw new IllegalStateException("Missing host database binding for plugin");
                var manager = new JdbcTransactionManager(database.source());
                dataSource = new PluginDataSource(database, descriptor, manager);
                var jdbc = new JdbcTemplate(dataSource);
                var named = new NamedParameterJdbcTemplate(jdbc);
                beans.registerSingleton("dataSource", dataSource);
                beans.registerSingleton("jdbcTemplate", jdbc);
                beans.registerSingleton("namedParameterJdbcTemplate", named);
                beans.registerSingleton("jdbcClient", JdbcClient.create(named));
                transactions = manager;
                // A host JPA read must not enlist the plugin's JDBC connection, even for the same pool.
                hostReads = new TransactionTemplate(transactions);
                hostReads.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
            }
            configureTransactions(components, transactions, descriptor.hasJournal());
            context.register(components.toArray(Class[]::new));
            context.refresh();
            for (var task : descriptor.tasks()) {
                var type = components.stream().filter(c -> c.getName().equals(task.handler()))
                        .findFirst().orElseThrow();
                if (!PluginTask.class.isAssignableFrom(type))
                    throw new IllegalArgumentException("Expected PluginTask component");
                tasks.put(task.id(), (PluginTask)context.getBean(type));
            }
            for (var route : routes) {
                endpoints.put(route.id(), new Endpoint(context.getBean(route.owner()), route));
                identities.put(route.id(), route.identity());
            }
        } catch (ClassNotFoundException failure) {
            close();
            throw new IllegalArgumentException("Missing plugin component", failure);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    private void configureTransactions(List<Class<?>> components, PlatformTransactionManager manager, boolean atomicWrites) {
        var attributes = new AnnotationTransactionAttributeSource(false);
        boolean needed = false;
        for (var type : components) {
            for (var method : type.getDeclaredMethods()) {
                var transaction = attributes.getTransactionAttribute(method, type);
                if (method.isSynthetic() || transaction == null) continue;
                if (atomicWrites && transaction.getPropagationBehavior() != TransactionDefinition.PROPAGATION_REQUIRED)
                    throw new IllegalArgumentException("Journaled writes require a single plugin transaction");
                if (Modifier.isFinal(type.getModifiers()) || Modifier.isFinal(method.getModifiers())
                        || Modifier.isPrivate(method.getModifiers()) || Modifier.isStatic(method.getModifiers()))
                    throw new IllegalArgumentException("Plugin transaction needs a proxyable method: " + method);
                needed = true;
            }
        }
        if (!needed) return;
        if (manager == null) throw new IllegalStateException("No plugin transaction manager");
        var advisor = new BeanFactoryTransactionAttributeSourceAdvisor();
        advisor.setTransactionAttributeSource(attributes);
        advisor.setAdvice(new TransactionInterceptor((org.springframework.transaction.TransactionManager) manager, attributes));
        context.getBeanFactory().registerSingleton("pluginTransactions", advisor);
        context.registerBean(DefaultAdvisorAutoProxyCreator.class, () -> {
            var proxies = new DefaultAdvisorAutoProxyCreator();
            proxies.setProxyTargetClass(true);
            return proxies;
        });
    }

    private Invocation invocation() {
        return Objects.requireNonNull(current.get(), "No active plugin invocation");
    }

    @Override public Map<String, String> handlers() { return Map.copyOf(identities); }
    @Override public void executeTask(PluginTask.Context task) {
        PluginTask handler = tasks.get(task.typeId());
        if (handler == null) throw new IllegalArgumentException("Task is not registered");
        handler.execute(task);
    }

    @Override public boolean ready() { return context.isActive(); }

    @Override public Object invoke(String endpoint, PluginRequest request, PluginAccess access) {
        var method = Objects.requireNonNull(endpoints.get(endpoint), "Unknown endpoint");
        if (current.get() != null) throw new IllegalStateException("Nested plugin invocation");
        var scoped = hostReads == null ? access : new HostReads(access, hostReads);
        current.set(new Invocation(request, scoped));
        try {
            // Serialize bundle DTOs inside the transaction so a bad result also rolls back its receipt.
            java.util.function.Supplier<Object> call = () ->
                    json.readValue(json.writeValueAsBytes(method.call(request, scoped, json)), Object.class);
            if (dataSource == null) return call.get();
            var caller = access instanceof PluginInvocation host ? host : null;
            return dataSource.invoke(endpoint, method.verb, request, scoped,
                    caller == null ? null : (table, action) -> hostReads.execute(tx -> caller.records(table, action)),
                    () -> Objects.requireNonNull(caller).command(), call);
        } finally {
            current.remove();
        }
    }

    private static final class HostReads implements PluginAccess, PublishedConfiguration {
        private final PluginAccess access;
        private final TransactionTemplate outside;
        private final Map<String, List<Option>> dictionaries = new HashMap<>();
        private final Map<String, Integer> parameters = new HashMap<>();
        private final TransactionSynchronization check = new TransactionSynchronization() {
            @Override public void beforeCommit(boolean readOnly) {
                if (readOnly) return;
                outside.executeWithoutResult(tx -> {
                    var effective = access.configuration();
                    dictionaries.forEach((key, options) -> same(options, effective.dictionary(key)));
                    parameters.forEach((key, value) -> same(value, effective.integer(key)));
                });
            }
        };
        HostReads(PluginAccess access, TransactionTemplate outside) {
            this.access = access;
            this.outside = outside;
        }
        @Override public void requireActive() { outside.executeWithoutResult(tx -> access.requireActive()); }
        @Override public Map<String, ?> read(String id) { return outside.execute(tx -> access.read(id)); }
        @Override public PublishedConfiguration configuration() { return this; }
        private void same(Object expected, Object actual) {
            if (!Objects.equals(expected, actual))
                throw new com.abluepoint.summer.common.error.SummerException(
                        com.abluepoint.summer.common.error.CommonReturnCode.CONFLICT);
        }
        private void checkBeforeCommit() {
            if (TransactionSynchronizationManager.isSynchronizationActive()
                    && !TransactionSynchronizationManager.getSynchronizations().contains(check))
                TransactionSynchronizationManager.registerSynchronization(check);
        }
        @Override public List<Option> dictionary(String code) {
            var options = outside.execute(tx -> access.configuration().dictionary(code));
            same(dictionaries.computeIfAbsent(code, ignored -> options), options);
            checkBeforeCommit();
            return options;
        }
        @Override public int integer(String key) {
            var value = outside.execute(tx -> access.configuration().integer(key));
            same(parameters.computeIfAbsent(key, ignored -> value), value);
            checkBeforeCommit();
            return value;
        }
    }

    @Override public void close() {
        try {
            tasks.clear();
            context.close();
        } finally {
            endpoints.clear();
            identities.clear();
            json.getTypeFactory().clearCache();
            CachedIntrospectionResults.clearClassLoader(context.getClassLoader());
        }
    }

    private static final class Endpoint extends InvocableHandlerMethod {
        private final Arguments arguments;
        private final String verb;
        Endpoint(Object bean, ControllerMappings.Route route) {
            super(bean, route.method());
            this.arguments = route.arguments();
            this.verb = route.verb();
        }

        Object call(PluginRequest request, PluginAccess access, JsonMapper json) {
            try {
                return doInvoke(arguments.bind(request, access, json));
            } catch (RuntimeException failure) {
                throw failure;
            } catch (Exception e) {
                throw new IllegalStateException("Spring plugin invocation failed", e);
            }
        }
    }
}
