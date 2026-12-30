package com.abluepoint.summer.plugin.spring.internal.data;

import com.abluepoint.summer.plugin.api.PluginDataResource;
import com.abluepoint.summer.plugin.api.PluginInvocation;
import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;

import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Compile a small single-table CRUD grammar into fresh SQL. No user SQL fragment is sent through.
 * Values use bind markers. The caller never sees or binds the extra tenant parameter.
 */
record PluginSql(String text, int parameters, int tenantParameter, boolean read, List<String> hidden, int instanceParameter) {
    int index(int logical) throws SQLException {
        if (logical < 1 || logical > parameters) throw new SQLException("Invalid parameter index");
        return tenantParameter > 0 && logical >= tenantParameter ? logical + 1 + hidden.size() : logical;
    }

    void bind(java.sql.PreparedStatement statement, String tenant) throws SQLException {
        if (tenantParameter == 0) return;
        statement.setString(tenantParameter, tenant);
        for (int i = 0; i < hidden.size(); i++) statement.setString(tenantParameter + 1 + i, hidden.get(i));
    }

    void assignInstance(java.sql.PreparedStatement statement) throws SQLException {
        if (instanceParameter != 0) statement.setString(instanceParameter, UUID.randomUUID().toString());
    }

    static PluginSql row(PluginTables tables, String operation, PluginDataResource resource,
                         List<String> projection, PluginInvocation.Records range) throws SQLException {
        String query = "select " + String.join(",", projection) + " from " + resource.id()
                + " where " + resource.primaryKey() + "=?";
        var parser = new Parser(tables, operation, query, (name, action) -> range);
        parser.includeStamp = true;
        return parser.compile();
    }

    static PluginSql compile(PluginTables tables, String operation, String input, PluginInvocation.RecordPolicy policy)
            throws SQLException {
        return new Parser(tables, operation, input, policy).compile();
    }

    private static final class Parser {
        private static final Pattern TOKEN = Pattern.compile(
                "[a-zA-Z][a-zA-Z0-9_]*|[0-9]+|<=|>=|<>|!=|[<>=(),*?+\\-]|\\s+");
        private final PluginTables tables;
        private final String operation;
        private final List<String> tokens = new ArrayList<>();
        private PluginDataResource resource;
        private final PluginInvocation.RecordPolicy policy;
        private PluginInvocation.Records scope;
        private final List<String> hidden = new ArrayList<>();
        private String action;
        private int pos, parameters, tenant;
        private boolean read;
        private boolean includeStamp;
        private int instanceParameter;

        Parser(PluginTables tables, String operation, String sql, PluginInvocation.RecordPolicy policy) throws SQLException {
            this.tables = tables;
            this.operation = operation;
            this.policy = policy;
            if (sql == null || sql.length() > 16384) throw unsupported();
            var matcher = TOKEN.matcher(sql);
            for (int offset = 0; offset < sql.length(); offset = matcher.end()) {
                if (!matcher.region(offset, sql.length()).lookingAt() || tokens.size() >= 1024) throw unsupported();
                if (!matcher.group().isBlank()) tokens.add(matcher.group().toLowerCase(Locale.ROOT));
            }
        }

        PluginSql compile() throws SQLException {
            String verb = next();
            action = switch (verb) {
                case "select" -> "read";
                case "insert" -> "create";
                case "delete", "update" -> verb;
                default -> throw unsupported();
            };
            read = verb.equals("select");
            String sql = switch (verb) {
                case "select" -> select();
                case "insert" -> insert();
                case "update" -> update();
                case "delete" -> {
                    expect("from");
                    yield "DELETE FROM " + table() + where();
                }
                default -> throw unsupported();
            };
            if (pos != tokens.size()) throw unsupported();
            return new PluginSql(sql, parameters, tenant, read, List.copyOf(hidden), instanceParameter);
        }

        private String table() throws SQLException {
            resource = tables.resources.get(next());
            if (resource == null || !(read ? resource.read() : resource.write()).contains(operation))
                throw new SQLException("Plugin operation cannot access this table", "42000");
            if (resource.scope() != null) {
                if (!tables.tenant || policy == null) throw new SummerException(CommonReturnCode.FORBIDDEN);
                scope = policy.records(resource.id(), action);
                if (scope == null || !read && scope.empty() || action.equals("create") && !scope.canCreate())
                    throw new SummerException(CommonReturnCode.FORBIDDEN);
            }
            return tables.table(resource.id());
        }

        private String column() throws SQLException {
            String name = next();
            if (resource.columns().stream().noneMatch(c -> c.name().equals(name))) throw unsupported();
            return tables.column(name);
        }

        private String writableColumn(boolean update) throws SQLException {
            if (scope != null && (resource.scope().controls(peek()) || update && resource.primaryKey().equals(peek())))
                throw unsupported();
            return column();
        }

        private String select() throws SQLException {
            int from = tokens.indexOf("from");
            if (from < 2) throw unsupported();
            pos = from + 1;
            String table = table();
            int tail = pos;
            pos = 1;
            var selection = new ArrayList<String>();
            if (take("*")) {
                // Expand the projection to omit tenant_id and any columns from later releases.
                for (var column : resource.columns()) selection.add(tables.column(column.name()));
            } else do {
                String expr;
                if (Set.of("count","min","max","sum","avg").contains(peek()) && tokens.size() > pos + 1
                        && tokens.get(pos + 1).equals("(")) {
                    var fn = next().toUpperCase(Locale.ROOT);
                    expect("(");
                    expr = fn + "(" + (fn.equals("COUNT") && take("*") ? "*" : column()) + ")";
                    expect(")");
                } else expr = column();
                if (take("as")) {
                    String alias = next();
                    if (!alias.matches("[a-z][a-z0-9_]{0,47}")) throw unsupported();
                    expr += " AS " + tables.column(alias);
                }
                selection.add(expr);
            } while (take(","));
            if (pos != from) throw unsupported();
            if (includeStamp) {
                if (!tables.tracked.contains(resource.id()) || scope == null) throw unsupported();
                selection.add(tables.column(PluginTables.INSTANCE));
                selection.add(tables.column(PluginTables.CHANGE));
            }
            pos = tail;
            String sql = "SELECT " + String.join(",", selection) + " FROM " + table + where();
            if (take("order")) {
                expect("by");
                var order = new ArrayList<String>();
                do {
                    String col = column();
                    if (take("desc")) col += " DESC";
                    else if (take("asc")) col += " ASC";
                    order.add(col);
                } while (take(","));
                sql += " ORDER BY " + String.join(",", order);
            }
            if (take("limit")) {
                sql += " LIMIT " + number();
                if (take("offset")) sql += " OFFSET " + number();
            }
            return sql;
        }

        private String insert() throws SQLException {
            expect("into");
            String table = table();
            expect("(");
            var names = new LinkedHashSet<String>();
            do { if (!names.add(writableColumn(false))) throw unsupported(); } while (take(","));
            expect(")");
            expect("values");
            expect("(");
            var values = new ArrayList<String>();
            do { values.add(value()); } while (take(","));
            expect(")");
            if (values.size() != names.size()) throw unsupported();
            if (tables.tenant) {
                names.add(tables.column("tenant_id"));
                values.add("?");
                tenant = parameters + 1;
            }
            if (scope != null) {
                names.add(tables.column(resource.scope().owner()));
                names.add(tables.column(resource.scope().department()));
                values.add("?");
                values.add("?");
                hidden.add(scope.subject());
                hidden.add(scope.currentDepartment());
            }
            if (tables.tracked.contains(resource.id())) {
                names.add(tables.column(PluginTables.INSTANCE));
                names.add(tables.column(PluginTables.CHANGE));
                values.add("?");
                values.add("1");
                instanceParameter = tenant + hidden.size() + 1;
            }
            return "INSERT INTO " + table + " (" + String.join(",", names) + ") VALUES (" + String.join(",", values) + ")";
        }

        private String update() throws SQLException {
            String table = table();
            expect("set");
            var updates = new ArrayList<String>();
            do {
                String target = writableColumn(true);
                expect("=");
                String expr;
                if (peek().matches("[a-z].*") && !peek().equals("null")) {
                    expr = column();
                    if (!expr.equals(target)) throw unsupported();
                    if (take("+")) expr += " + " + number();
                    else if (take("-")) expr += " - " + number();
                    else throw unsupported();
                } else expr = value();
                updates.add(target + " = " + expr);
            } while (take(","));
            if (tables.tracked.contains(resource.id())) {
                String stamp = tables.column(PluginTables.CHANGE);
                updates.add(stamp + " = " + stamp + " + 1");
            }
            return "UPDATE " + table + " SET " + String.join(",", updates) + where();
        }

        private String where() throws SQLException {
            var predicates = new ArrayList<String>();
            if (tables.tenant) {
                tenant = parameters + 1;
                predicates.add(tables.column("tenant_id") + " = ?");
            }
            if (scope != null) {
                String owner = tables.column(resource.scope().owner());
                String department = tables.column(resource.scope().department());
                predicates.add("TRIM(" + owner + ") <> '' AND TRIM(" + department + ") <> ''");
                if (!scope.all()) {
                    var allowed = new ArrayList<String>();
                    if (scope.self()) {
                        allowed.add(owner + " = ?");
                        hidden.add(scope.subject());
                    }
                    if (!scope.departments().isEmpty()) {
                        String markers = String.join(",", Collections.nCopies(scope.departments().size(), "?"));
                        allowed.add(department + " IN (" + markers + ")");
                        hidden.addAll(scope.departments());
                    }
                    predicates.add(allowed.isEmpty() ? "1=0" : "(" + String.join(" OR ", allowed) + ")");
                }
            }
            if (take("where")) predicates.add("(" + expression(0) + ")");
            return predicates.isEmpty() ? "" : " WHERE " + String.join(" AND ", predicates);
        }

        private String expression(int depth) throws SQLException {
            if (depth > 24) throw unsupported();
            var parts = new ArrayList<String>();
            while (true) {
                if (take("(")) {
                    parts.add("(" + expression(depth + 1) + ")");
                    expect(")");
                } else {
                    String name = column();
                    if (take("is")) {
                        boolean not = take("not");
                        expect("null");
                        parts.add(name + (not ? " IS NOT NULL" : " IS NULL"));
                    } else if (take("in")) {
                        expect("(");
                        var args = new ArrayList<String>();
                        do { args.add(value()); } while (take(","));
                        expect(")");
                        parts.add(name + " IN (" + String.join(",", args) + ")");
                    } else {
                        String op = next();
                        if (!Set.of("=","!=","<>","<",">","<=",">=","like").contains(op)) throw unsupported();
                        parts.add(name + " " + op + " " + value());
                    }
                }
                if (take("and")) parts.add("AND");
                else if (take("or")) parts.add("OR");
                else return String.join(" ", parts);
            }
        }

        private String value() throws SQLException { return take("null") ? "NULL" : number(); }

        private String number() throws SQLException {
            if (take("?")) {
                parameters++;
                return "?";
            }
            String number = next();
            if (!number.matches("0|[1-9][0-9]{0,17}")) throw unsupported();
            return Long.toString(Long.parseLong(number));
        }

        private String peek() { return pos < tokens.size() ? tokens.get(pos) : ""; }
        private String next() throws SQLException {
            if (pos >= tokens.size()) throw unsupported();
            return tokens.get(pos++);
        }
        private boolean take(String token) {
            if (!token.equals(peek())) return false;
            pos++;
            return true;
        }
        private void expect(String token) throws SQLException { if (!take(token)) throw unsupported(); }
        private SQLException unsupported() {
            return new SQLFeatureNotSupportedException("Unsupported plugin SQL or undeclared column at token " + pos);
        }
    }
}
