package com.abluepoint.summer.plugin.spring.internal.data;

import com.abluepoint.summer.plugin.api.PluginSnapshot;
import com.abluepoint.summer.plugin.api.PluginInvocation;
import com.abluepoint.summer.plugin.spi.PluginAccess;
import com.abluepoint.summer.plugin.spi.PluginRequest;
import org.springframework.jdbc.support.JdbcTransactionManager;
import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.plugin.spring.api.PluginDatabase;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronization;

import java.lang.reflect.*;
import java.sql.*;
import java.util.*;
import java.util.function.Supplier;

/** An application-scoped DataSource. Handles belong to one synchronous, authorized invocation. */
public final class PluginDataSource extends AbstractDataSource {
    private final PluginTables tables;
    private final PluginSnapshot descriptor;
    private final BusinessJournal journal;
    private final TransactionAwareDataSourceProxy delegate;
    private final ThreadLocal<Scope> current = new ThreadLocal<>();

    public PluginDataSource(PluginDatabase db, PluginSnapshot snapshot) {
        this(db, snapshot, new JdbcTransactionManager(db.source()));
    }

    public PluginDataSource(PluginDatabase db, PluginSnapshot snapshot, JdbcTransactionManager transactions) {
        descriptor = snapshot;
        tables = PluginTables.prepare(db, snapshot);
        delegate = new TransactionAwareDataSourceProxy(db.source());
        journal = snapshot.hasJournal() ? new BusinessJournal(db, tables, snapshot.pluginId(), transactions) : null;
    }

    public Object invoke(String endpoint, String verb, PluginRequest request, PluginAccess access,
                         PluginInvocation.RecordPolicy policy, Supplier<PluginInvocation.Command> command,
                         Supplier<Object> call) {
        if (journal == null || !descriptor.journaled(endpoint))
            return during(endpoint, request.tenantId(), access::requireActive, policy, call);
        String action = switch (verb) {
            case "POST" -> "create";
            case "PUT", "PATCH" -> "update";
            case "DELETE" -> "delete";
            default -> throw new SummerException(CommonReturnCode.FORBIDDEN);
        };
        if (policy == null) throw new SummerException(CommonReturnCode.FORBIDDEN);
        var identity = command.get();
        var authorized = new TreeMap<String, PluginInvocation.Records>();
        for (var resource : tables.resources.values()) {
            if (resource.scope() == null || !resource.write().contains(endpoint)) continue;
            var range = policy.records(resource.id(), action);
            if (!identity.actor().equals(range.subject()) || range.empty() || "create".equals(action) && !range.canCreate())
                throw new SummerException(CommonReturnCode.FORBIDDEN);
            authorized.put(resource.id(), range);
        }
        String proof = BusinessJournal.digest(authorized);
        Runnable verifyRange = () -> {
            access.requireActive();
            authorized.forEach((name, expected) -> {
                if (!expected.equals(policy.records(name, action))) throw new SummerException(CommonReturnCode.FORBIDDEN);
            });
        };
        Runnable replay = () -> {
            var reads = descriptor.configurationReads().get(endpoint);
            if (reads != null) {
                reads.dictionaries().forEach(code -> access.configuration().dictionary(code));
                reads.parameters().forEach(key -> access.configuration().integer(key));
            }
            verifyRange.run();
        };
        return journal.execute(endpoint, request, identity, proof, () ->
                during(endpoint, request.tenantId(), verifyRange, policy, () -> {
                    Object response = call.get();
                    return new BusinessJournal.Result(response, current.get().ranges.changed);
                }), replay);
    }

    public <T> T during(String endpoint, String tenant, Supplier<T> call) {
        return during(endpoint, tenant, () -> {}, call);
    }

    public <T> T during(String endpoint, String tenant, Runnable requireActive, Supplier<T> call) {
        return during(endpoint, tenant, requireActive, null, call);
    }

    public <T> T during(String endpoint, String tenant, Runnable requireActive, PluginInvocation.RecordPolicy policy,
                        Supplier<T> call) {
        if (current.get() != null || tables.tenant != (tenant != null))
            throw new IllegalStateException("Plugin data scope mismatch");
        var ranges = new Ranges(policy);
        var guard = new TransactionSynchronization() {
            @Override public void beforeCommit(boolean readOnly) {
                requireActive.run();
                ranges.verify();
            }
        };
        var scope = new Scope(endpoint, tenant, new HashSet<>(), requireActive, guard, ranges);
        current.set(scope);
        try {
            var result = call.get();
            if (!ranges.write) ranges.verify();
            return result;
        } finally {
            current.remove();
            for (Connection c : scope.connections()) {
                try { c.close(); } catch (SQLException e) { logger.warn("Cannot release plugin connection", e); }
            }
        }
    }

    private record Scope(String operation, String tenant, Set<Connection> connections,
                         Runnable requireActive, TransactionSynchronization guard, Ranges ranges) {}

    private static final class Ranges implements PluginInvocation.RecordPolicy {
        private record Key(String table, String action) {}
        private final PluginInvocation.RecordPolicy source;
        private final Map<Key, PluginInvocation.Records> used = new HashMap<>();
        private boolean write;
        private boolean changed;
        void record(long count) { changed |= count > 0 || count == Statement.SUCCESS_NO_INFO; }
        Ranges(PluginInvocation.RecordPolicy source) { this.source = source; }
        @Override public PluginInvocation.Records records(String table, String action) {
            if (source == null) throw new SummerException(CommonReturnCode.FORBIDDEN);
            write |= !"read".equals(action);
            return used.computeIfAbsent(new Key(table, action), key -> source.records(table, action));
        }
        void verify() {
            used.forEach((key, expected) -> {
                if (!expected.equals(source.records(key.table(), key.action())))
                    throw new SummerException(CommonReturnCode.FORBIDDEN);
            });
        }
    }

    @Override public Connection getConnection() throws SQLException {
        var scope = current.get();
        if (scope == null) throw new SQLException("Plugin invocation required");
        Connection conn = delegate.getConnection();
        scope.connections.add(conn);
        return proxy(Connection.class, (self, method, args) -> {
            String name = method.getName();
            if (name.equals("isClosed")) return scope != current.get() || conn.isClosed();
            if (name.equals("close") && !scope.connections.contains(conn)) return null;
            active(scope, conn);
            return switch (name) {
                case "close" -> {
                    conn.close();
                    scope.connections.remove(conn);
                    yield null;
                }
                case "prepareStatement" -> {
                    if (args.length != 1) throw unsupported();
                    yield new Query(scope, conn, (Connection) self).prepare((String) args[0]);
                }
                case "createStatement" -> {
                    if (method.getParameterCount() != 0) throw unsupported();
                    yield proxy(Statement.class, new Query(scope, conn, (Connection) self));
                }
                case "getAutoCommit", "isReadOnly", "isValid", "getTransactionIsolation",
                     "getWarnings", "clearWarnings" -> invokeOn(method, conn, args);
                case "isWrapperFor" -> false;
                default -> throw unsupported();
            };
        });
    }

    @Override public Connection getConnection(String user, String password) throws SQLException { throw unsupported(); }

    private void active(Scope scope, Connection connection) throws SQLException {
        if (scope != current.get() || !scope.connections.contains(connection) || connection.isClosed())
            throw new SQLException("Expired plugin connection");
    }

    private final class Query implements InvocationHandler {
        private final Scope scope;
        private final Connection conn;
        private final Connection facade;
        private final Map<Method,Object[]> settings = new LinkedHashMap<>();
        private PluginSql sql;
        private PreparedStatement statement;
        private boolean closed;

        Query(Scope scope, Connection conn, Connection facade) {
            this.scope = scope;
            this.conn = conn;
            this.facade = facade;
        }

        PreparedStatement prepare(String input) throws SQLException {
            compile(input);
            return proxy(PreparedStatement.class, this);
        }

        private void compile(String input) throws SQLException {
            if (statement != null) statement.close();
            sql = PluginSql.compile(tables, scope.operation, input, scope.ranges);
            checkWrite();
            statement = conn.prepareStatement(sql.text());
            sql.bind(statement, scope.tenant);
        }

        private void checkWrite() throws SQLException {
            if (sql.read()) return;
            if (scope.ranges.write && (!TransactionSynchronizationManager.isActualTransactionActive()
                    || !TransactionSynchronizationManager.isSynchronizationActive() || conn.getAutoCommit()))
                throw new SQLException("Scoped plugin writes require a managed transaction", "25000");
            scope.requireActive.run();
            if (TransactionSynchronizationManager.isCurrentTransactionReadOnly())
                throw new SQLException("Read-only plugin transaction", "25006");
            if (TransactionSynchronizationManager.isSynchronizationActive()
                    && !TransactionSynchronizationManager.getSynchronizations().contains(scope.guard))
                TransactionSynchronizationManager.registerSynchronization(scope.guard);
        }

        @Override public Object invoke(Object self, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if (name.equals("isClosed")) return closed || scope != current.get() || facade.isClosed();
            if (name.equals("close") && (closed || facade.isClosed())) return null;
            active(scope, conn);
            if (closed) throw new SQLException("Closed plugin statement");
            boolean prepared = self instanceof PreparedStatement;
            if (name.equals("close")) {
                closed = true;
                if (statement != null) statement.close();
                return null;
            }
            if (name.equals("getConnection")) return facade;
            if (name.equals("isWrapperFor")) return false;
            if (Set.of("setFetchSize","setMaxRows","setQueryTimeout","setFetchDirection").contains(name)) {
                if (prepared) return invokeOn(method, statement, args);
                settings.put(method, args);
                return null;
            }
            if (prepared && name.startsWith("set") && method.getDeclaringClass() == PreparedStatement.class
                    && args != null && args[0] instanceof Integer index) {
                args[0] = sql.index(index);
                return invokeOn(method, statement, args);
            }
            if (prepared && name.equals("clearParameters")) {
                statement.clearParameters();
                sql.bind(statement, scope.tenant);
                return null;
            }
            if (Set.of("execute","executeQuery","executeUpdate","executeLargeUpdate").contains(name)) {
                if (prepared && args != null || !prepared && (args == null || args.length != 1)) throw unsupported();
                if (!prepared) {
                    compile((String) args[0]);
                    if (sql.parameters() != 0) throw unsupported();
                    for (var option : settings.entrySet()) invokeOn(option.getKey(), statement, option.getValue());
                }
                scope.ranges.verify();
                checkWrite();
                sql.assignInstance(statement);
                Object result = switch (name) {
                    case "executeQuery" -> rows(statement.executeQuery(), (Statement) self);
                    case "executeUpdate" -> statement.executeUpdate();
                    case "executeLargeUpdate" -> statement.executeLargeUpdate();
                    default -> statement.execute();
                };
                if (!sql.read()) scope.ranges.record(result instanceof Number count
                        ? count.longValue() : statement.getUpdateCount());
                return result;
            }
            if (statement == null) throw unsupported();
            if (prepared && args == null && Set.of("addBatch","clearBatch","executeBatch","executeLargeBatch").contains(name)) {
                scope.ranges.verify();
                checkWrite();
                if (name.equals("addBatch")) sql.assignInstance(statement);
                var result = invokeOn(method, statement, args);
                if (result instanceof int[] counts) for (int count : counts) scope.ranges.record(count);
                if (result instanceof long[] counts) for (long count : counts) scope.ranges.record(count);
                return result;
            }
            return switch (name) {
                case "getResultSet" -> rows(statement.getResultSet(), (Statement) self);
                case "getUpdateCount", "getLargeUpdateCount", "getWarnings", "clearWarnings", "getFetchSize",
                     "getMaxRows", "getQueryTimeout", "cancel" -> invokeOn(method, statement, args);
                default -> throw unsupported();
            };
        }

        private ResultSet rows(ResultSet result, Statement owner) {
            if (result == null) return null;
            return proxy(ResultSet.class, (self, method, args) -> {
                String name = method.getName();
                if (name.equals("isClosed")) return owner.isClosed() || result.isClosed();
                if (name.equals("close") && owner.isClosed()) return null;
                active(scope, conn);
                if (name.equals("getStatement")) return owner;
                if (name.equals("isWrapperFor")) return false;
                if (name.equals("getMetaData")) {
                    var metadata = result.getMetaData();
                    return proxy(ResultSetMetaData.class, (ignored, m, a) -> {
                        active(scope, conn);
                        if (m.getName().equals("unwrap")) throw unsupported();
                        if (m.getName().equals("isWrapperFor")) return false;
                        return invokeOn(m, metadata, a);
                    });
                }
                if (name.startsWith("get") || Set.of("next","wasNull","close","findColumn").contains(name))
                    return invokeOn(method, result, args);
                throw unsupported();
            });
        }
    }

    private static Object invokeOn(Method method, Object target, Object[] args) throws Throwable {
        try { return method.invoke(target, args); }
        catch (InvocationTargetException ex) { throw ex.getCause(); }
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (self, method, args) -> {
            if (method.getDeclaringClass() != Object.class) return handler.invoke(self, method, args);
            return switch (method.getName()) {
                case "toString" -> "Plugin " + type.getSimpleName();
                case "hashCode" -> System.identityHashCode(self);
                case "equals" -> self == args[0];
                default -> throw unsupported();
            };
        }));
    }

    private static SQLException unsupported() {
        return new SQLFeatureNotSupportedException("Not available on a scoped plugin data source");
    }
}
