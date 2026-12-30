package com.abluepoint.summer.sample.plugin;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.mvc.request.RequestIdAccessor;
import com.abluepoint.summer.plugin.spring.api.PluginDatabase;
import com.abluepoint.summer.plugin.spring.api.PluginDatabaseProvider;
import com.abluepoint.summer.sample.customer.CustomerAuditService;
import com.abluepoint.summer.sample.error.IdempotencyKey;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.commons.codec.digest.DigestUtils;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.time.Instant;
import java.util.*;

/** Durable per-plugin bindings. Only the host can resolve a registered pool. */
@Service
final class PluginDataSources implements PluginDatabaseProvider {
    record Input(String pluginId, String mode, String tablePrefix, String schema, boolean initialize,
                 String sourceBean, String migrationBean) {}
    record View(Input binding, long revision, boolean removed, String updatedBy, Instant updatedAt) {}
    record Page(List<View> items, List<String> sources, String defaultSource, List<String> locked,
                List<String> pluginIds) {}
    record Check(String product) {}
    record Resolved(PluginDatabase database, long revision) {}

    private final PluginDataSourceBindings bindings;
    private final PluginRepository plugins;
    private final ListableBeanFactory beans;
    private final TransactionTemplate transactions;
    private final HttpServletRequest request;
    private final RequestIdAccessor requestId;
    private final CustomerAuditService audit;
    private final JsonMapper json;

    PluginDataSources(PluginDataSourceBindings bindings, PluginRepository plugins, ListableBeanFactory beans,
                      TransactionTemplate transactions, HttpServletRequest request, RequestIdAccessor requestId,
                      CustomerAuditService audit, JsonMapper json) {
        this.bindings = bindings;
        this.plugins = plugins;
        this.beans = beans;
        this.transactions = transactions;
        this.request = request;
        this.requestId = requestId;
        this.audit = audit;
        this.json = json;
    }

    private List<String> sources() {
        return Arrays.stream(beans.getBeanNamesForType(DataSource.class, false, false))
                .filter(name -> name.matches("[a-zA-Z][a-zA-Z0-9_.-]{0,119}") && !name.startsWith("scopedTarget."))
                .sorted().toList();
    }

    private DataSource resolve(String name) {
        if (name == null || !sources().contains(name))
            throw invalid("请选择可用的数据源");
        return beans.getBean(name, DataSource.class);
    }

    private PluginDatabase database(Input input) {
        if (!input.initialize() && input.migrationBean() != null)
            throw invalid("未开启初始化时不能指定建表数据源");
        var namespace = new PluginDatabase.Namespace(PluginDatabase.Mode.valueOf(input.mode()),
                input.tablePrefix(), input.schema(), input.initialize());
        var source = resolve(input.sourceBean());
        var migration = input.migrationBean() == null ? source : resolve(input.migrationBean());
        return new PluginDatabase(source, migration, namespace);
    }

    private Optional<PluginDataSourceBinding> binding(String pluginId) {
        return bindings.findFirstByPluginIdOrderByRevisionDesc(pluginId).filter(b -> !b.removed);
    }

    @Override public PluginDatabase find(String pluginId) {
        return binding(pluginId).map(b -> validate(b.input())).orElse(null);
    }

    Resolved resolveCurrent(String pluginId) {
        var row = binding(pluginId).orElseThrow(() -> invalid("请先在数据源管理中配置绑定"));
        return new Resolved(validate(row.input()), row.revision);
    }

    @Override public Optional<PluginDatabase.Mode> mode(String pluginId) {
        return binding(pluginId).map(b -> PluginDatabase.Mode.valueOf(b.mode));
    }

    private View view(PluginDataSourceBinding row) {
        return new View(row.input(), row.revision, row.removed, row.actor, row.changedAt);
    }

    private PluginDatabase validate(Input input) {
        var db = database(input);
        var all = new LinkedHashMap<String, PluginDatabase>();
        for (var row : bindings.currentBindings()) {
            if (!row.pluginId.equals(input.pluginId())) all.put(row.pluginId, database(row.input()));
        }
        all.put(input.pluginId(), db);
        PluginDatabase.validate(all);
        return db;
    }

    Page list(Collection<String> pending, Collection<ApprovedPluginRelease> approved) {
        var locked = new TreeSet<>(pending);
        var ids = new TreeSet<String>();
        approved.forEach(candidate -> ids.add(candidate.pluginId()));
        for (var plugin : plugins.findAll()) {
            if (plugin.status() != PluginStatus.UNINSTALLED) ids.add(plugin.pluginId());
            if (plugin.status() == PluginStatus.ENABLED) locked.add(plugin.pluginId());
        }
        var items = bindings.currentBindings().stream().map(this::view).toList();
        var sources = sources();
        var primary = beans.getBeanProvider(DataSource.class).getIfUnique();
        String defaultSource = sources.stream().filter(name -> beans.getBean(name, DataSource.class) == primary)
                .findFirst().orElse(null);
        return new Page(items, sources, defaultSource, List.copyOf(locked), List.copyOf(ids));
    }

    /** Test connectivity and namespaces without loading bundles or running DDL. */
    Check check(Input input) {
        try {
            var db = validate(input);
            var product = probe(db.source(), db.namespace());
            if (db.namespace().initialize() && db.migrationSource() != db.source()
                    && !product.equals(probe(db.migrationSource(), null)))
                throw invalid("运行与建表数据源的数据库类型不一致");
            return new Check(product);
        } catch (IllegalArgumentException error) {
            throw invalid("请检查隔离方式、保留名称，以及与其他插件重叠的表前缀或 Schema");
        } catch (IllegalStateException | SQLException error) {
            throw invalid("数据源连接失败，请检查所选数据源的可用性");
        }
    }

    private String probe(DataSource source, PluginDatabase.Namespace namespace) throws SQLException {
        try (var connection = source.getConnection()) {
            if (!connection.isValid(5)) throw new SQLException("Invalid connection");
            var product = connection.getMetaData().getDatabaseProductName();
            if (!Set.of("MySQL","H2","PostgreSQL").contains(product)) throw invalid("不支持该数据库类型");
            if (namespace != null) {
                String shared = product.equals("MySQL") ? connection.getCatalog() : connection.getSchema();
                if (namespace.mode() == PluginDatabase.Mode.TABLE_PREFIX && (shared == null || shared.isBlank()))
                    throw invalid("所选数据源未指定默认数据库");
                if (namespace.mode() == PluginDatabase.Mode.SCHEMA && namespace.schema().equalsIgnoreCase(shared)
                        && beans.getBeanProvider(DataSource.class).getIfUnique() == source)
                    throw invalid("独立 Schema 不能与平台主库同名");
            }
            return product;
        }
    }

    // The single-node lifecycle coordinator serializes this method with prepare, activate and drain.
    View change(String id, Input input, Authentication actor, Runnable reauthorize, boolean pending) {
        var key = request.getHeader("Idempotency-Key");
        IdempotencyKey.require(key,128);
        var match = request.getHeader("If-Match");
        if (match == null || !match.matches("\"[0-9]{1,18}\"")) throw invalid("请提供数据源配置修订号");
        long expected = Long.parseLong(match.substring(1, match.length()-1));
        String op = DigestUtils.sha256Hex(json.writeValueAsBytes(List.of(actor.getName(), key)));
        boolean remove = input == null;
        String fingerprint = DigestUtils.sha256Hex(json.writeValueAsBytes(
                Arrays.asList(id,expected,input)));
        var receipt = bindings.findById(op);
        if (receipt.isPresent()) {
            if (!receipt.get().fingerprint.equals(fingerprint)) throw new SummerException(CommonReturnCode.IDEMPOTENCY_CONFLICT);
            return view(receipt.get());
        }
        if (pending) throw invalid("插件正在清理，请稍后重试");
        var last = bindings.findFirstByPluginIdOrderByRevisionDesc(id).orElse(null);
        boolean bound = last != null && !last.removed;
        if ((bound ? last.revision : 0) != expected || remove && !bound)
            throw new SummerException(CommonReturnCode.CONFLICT);
        if (!remove) check(input);
        return transactions.execute(tx -> {
            reauthorize.run();
            if (plugins.lock(id).filter(p -> p.status() == PluginStatus.ENABLED).isPresent())
                throw invalid("请先停用插件，再修改数据源");
            String rid = requestId.currentRequestId();
            var row = new PluginDataSourceBinding(op, fingerprint, remove ? last.input() : input,
                    last == null ? 1L : last.revision + 1, remove, actor.getName(), rid);
            bindings.saveAndFlush(row);
            audit.recordResourceSuccess("plugin:" + id, remove ? "PLUGIN_DATABASE_REMOVE" : "PLUGIN_DATABASE_SAVE",
                    rid, actor);
            return view(row);
        });
    }

    private static SummerException invalid(String text) {
        return SummerException.withMessage(PluginReturnCode.INVALID, text);
    }
}
