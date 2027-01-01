package com.abluepoint.summer.sample.plugin;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.mvc.request.RequestIdAccessor;
import com.abluepoint.summer.plugin.api.PluginRelease;
import com.abluepoint.summer.plugin.api.PluginRuntime;
import com.abluepoint.summer.plugin.api.PluginSnapshot;
import com.abluepoint.summer.sample.catalog.PublishedDictionaryOptions;
import com.abluepoint.summer.sample.customer.CustomerAuditService;
import com.abluepoint.summer.sample.error.IdempotencyKey;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.persistence.EntityManager;
import com.abluepoint.summer.sample.resource.PluginPublications;
import org.springframework.context.ApplicationEventPublisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/** Single-node coordinator. Only the short publication step holds a database write transaction. */
@Service
final class OsgiPluginOperations {
    private static final Logger LOG = LoggerFactory.getLogger(OsgiPluginOperations.class);
    private static final String UNSUPPORTED = "Installed package missing or incompatible with Spring MVC";
    enum Action { REGISTER, ENABLE, DISABLE, UNINSTALL }

    private final PluginRepository plugins;
    private final EntityManager entities;
    private final PluginPublications publications;
    private final ApplicationEventPublisher events;
    private final PluginReleases releases;
    private final PluginOperations operations;
    private final PluginCatalog catalog;
    private final PluginAuditDelivery businessAudits;
    private final ObjectProvider<PluginRuntime> runtimes;
    private final CustomerAuditService audit;
    private final RequestIdAccessor requestId;
    private final HttpServletRequest request;
    private final TransactionTemplate transactions;
    private final JsonMapper json;
    private volatile PluginRuntime runtime;
    private final Map<String, PluginRelease> pendingCleanup = new java.util.concurrent.ConcurrentHashMap<>();

    OsgiPluginOperations(PluginRepository plugins, PluginReleases releases, PluginOperations operations,
                         PluginCatalog catalog, ObjectProvider<PluginRuntime> runtimes, CustomerAuditService audit,
                         RequestIdAccessor requestId, HttpServletRequest request, TransactionTemplate transactions,
                         JsonMapper json, EntityManager entities, PluginPublications publications,
                         ApplicationEventPublisher events,
                         PluginAuditDelivery businessAudits) {
        this.businessAudits = businessAudits;
        this.publications = publications;
        this.events = events;
        this.entities = entities;
        this.plugins = plugins;
        this.releases = releases;
        this.operations = operations;
        this.catalog = catalog;
        this.runtimes = runtimes;
        this.audit = audit;
        this.requestId = requestId;
        this.request = request;
        this.transactions = transactions;
        this.json = json;
    }

    @EventListener(ApplicationReadyEvent.class)
    @org.springframework.core.annotation.Order(0)
    synchronized void restore() {
        try {
            runtime = runtimes.getIfAvailable();
        } catch (RuntimeException e) {
            LOG.error("OSGi startup failed, plugins unavailable ({})", e.getClass().getSimpleName());
            return;
        }
        if (runtime == null) return;
        for (var entity : plugins.findAll()) {
            if (entity.status() != PluginStatus.ENABLED) continue;
            var release = installed(entity);
            if (release == null || runtime.ready(revision(entity))) continue;
            try {
                verifyPublished(release, runtime.prepare(release));
                runtime.activate(revision(entity));
            } catch (RuntimeException e) {
                LOG.warn("Unable to restore plugin {} {} ({})", entity.pluginId(), entity.version(), e.getClass().getSimpleName());
                cleanup(release);
            }
        }
    }

    synchronized PluginPackageView inspectPackage(java.io.InputStream input, Authentication actor) {
        if (runtime == null) throw new SummerException(PluginReturnCode.INCOMPATIBLE);
        PluginRuntime.Upload upload;
        try {
            upload = runtime.inspectUpload(input);
        } catch (IllegalArgumentException invalid) {
            throw SummerException.withMessage(PluginReturnCode.INVALID, "Invalid Summer plugin package", invalid);
        }
        boolean reserved = false;
        try {
            var snapshot = upload.snapshot();
            var declaration = json.readTree(snapshot.declaration());
            var menus = publications.pages(snapshot).entrySet().stream().map(page -> new PluginPackageMenu(
                    "plugins/" + snapshot.pluginId() + "/" + page.getKey(),
                    page.getValue().path("titleKey").asString(snapshot.displayName()),
                    page.getValue().path("clientCode").asString(PublishedDictionaryOptions.WEB_CLIENT))).toList();
            var endpoints = endpointViews(publications.declaredOperations(snapshot));
            var current = plugins.findById(snapshot.pluginId()).filter(p -> p.status() != PluginStatus.UNINSTALLED);
            var release = upload.release();
            var view = new PluginPackageView(snapshot.pluginId(), snapshot.displayName(), release.version(),
                    snapshot.domain(), upload.main().symbolicName(), upload.name(), upload.vendor(), upload.description(),
                    declaration.path("spiRange").asString(null), declaration.path("uiSdkRange").asString(null),
                    upload.main().sha256(), release.publisher(), release.artifactDigest(),
                    current.map(PluginEntity::version).orElse(null), menus, endpoints,
                    catalog.database(snapshot), configurationReads(snapshot), details(snapshot), taskTypes(snapshot));
            if (current.isEmpty()) {
                catalog.remember(actor, upload);
                reserved = true;
            }
            return view;
        } finally {
            if (!reserved) upload.close();
        }
    }

    private static List<PluginTaskView> taskTypes(PluginSnapshot snapshot) {
        return snapshot.tasks().stream().map(task -> new PluginTaskView(
                task.id(), task.name(), task.description(), task.parameters())).toList();
    }

    private static List<PluginDetailView> details(PluginSnapshot snapshot) {
        var grants = snapshot.fileGrants().values();
        return new TreeMap<>(snapshot.details()).values().stream().map(d -> new PluginDetailView(
                d.id(),d.resource(),d.version(),d.columns(),grants.stream().filter(f -> f.detail().equals(d))
                .map(f -> f.category()).distinct().sorted().toList())).toList();
    }

    private static List<PluginConfigurationReadView> configurationReads(PluginSnapshot snapshot) {
        return snapshot.configurationReads().entrySet().stream().sorted(Map.Entry.comparingByKey())
                .map(e -> new PluginConfigurationReadView(e.getKey(),
                        e.getValue().dictionaries().stream().sorted().toList(),
                        e.getValue().parameters().stream().sorted().toList())).toList();
    }

    private static List<PluginHttpOperationView> endpointViews(Map<String, PluginPublications.Operation> operations) {
        return operations.values().stream().sorted(Comparator.comparing(PluginPublications.Operation::id))
                .map(op -> new PluginHttpOperationView(op.method(), op.pattern().getPatternString())).toList();
    }

    synchronized PluginJournalView retryAudit(String id) {
        var entry = publications.entries().stream().filter(e -> e.id().equals(id)).findFirst().orElseThrow(
                () -> new SummerException(CommonReturnCode.NOT_FOUND));
        if (entry.revision().revision() != requestedRevision()) throw new SummerException(CommonReturnCode.CONFLICT);
        if (!entry.snapshot().hasJournal()) throw new SummerException(PluginReturnCode.INVALID);
        businessAudits.afterCommit(entry);
        return businessAudits.inspect(entry);
    }

    void requireDelivered(String id) {
        publications.entries().stream().filter(e -> e.id().equals(id)).findFirst().ifPresent(businessAudits::requireDelivered);
    }

    private long requestedRevision() {
        String condition = request.getHeader("If-Match");
        if (condition == null || !condition.matches("\"[0-9]{1,18}\"")
                || Collections.list(request.getHeaders("If-Match")).size() != 1)
            throw SummerException.withMessage(PluginReturnCode.INVALID, "If-Match must contain the quoted plugin revision");
        return Long.parseLong(condition.substring(1, condition.length() - 1));
    }

    synchronized PluginView change(Action action, String id, String version, String digest, Authentication actor,
                                   Runnable reauthorize) {
        String key = request.getHeader("Idempotency-Key");
        IdempotencyKey.require(key, 128);
        String condition = request.getHeader("If-Match");
        long expected = requestedRevision();
        String opId = hash(actor.getName(), key);
        String fingerprint = hash(action.name(), id, condition, version, digest);
        var receipt = operations.findById(opId).orElse(null);
        if (receipt != null) {
            if (!receipt.fingerprint.equals(fingerprint)) throw new SummerException(CommonReturnCode.IDEMPOTENCY_CONFLICT);
            return readReceipt(receipt);
        }

        var current = plugins.findById(id).orElse(null);
        checkRevision(current, action, expected);
        var pending = pendingCleanup.get(id);
        if (pending != null && action == Action.REGISTER) cleanup(pending);
        if (pendingCleanup.containsKey(id) && action != Action.DISABLE)
            throw SummerException.withMessage(CommonReturnCode.CONFLICT, "Previous feature still draining or unloading");
        var upload = action == Action.REGISTER ? catalog.preview(actor, id, version, digest) : null;
        var release = switch (action) {
            case REGISTER -> upload.release();
            case DISABLE -> pending != null ? pending : installed(current);
            case ENABLE -> installed(current);
            case UNINSTALL -> null;
        };
        boolean withdrawing = action == Action.DISABLE || action == Action.UNINSTALL;
        if (!withdrawing) {
            if (release == null) throw new SummerException(PluginReturnCode.INCOMPATIBLE);
            if (runtime == null) throw SummerException.withMessage(PluginReturnCode.INCOMPATIBLE, "OSGi runtime unavailable");
            checkIdentity(current, release);
            reauthorize.run();
            if (upload != null) {
                if (!upload.snapshot().dataResources().isEmpty() && "UNBOUND".equals(catalog.database(upload.snapshot()).mode()))
                    throw SummerException.withMessage(PluginReturnCode.INVALID, "请先在数据源管理中配置绑定");
                try {
                    upload.retain();
                } catch (IllegalArgumentException invalid) {
                    catalog.discard(actor, id, version, digest);
                    throw SummerException.withMessage(PluginReturnCode.UNTRUSTED,
                            "Upload the matching plugin package before installation", invalid);
                }
            }
        }
        String operation = action.name();
        if (action == Action.UNINSTALL) requireDelivered(id);
        PluginSnapshot snapshot = withdrawing ? null : prepare(action, release);
        boolean committed = false;
        try {
            PluginView view = transactions.execute(tx -> {
                reauthorize.run();
                if (action == Action.REGISTER || action == Action.UNINSTALL) {
                    PluginSnapshot previous = current == null ? null : json.readValue(
                            releases.findById(current.artifactDigest()).orElseThrow().snapshot, PluginSnapshot.class);
                    if (previous != null && snapshot != null && !previous.domain().equals(snapshot.domain()))
                        throw SummerException.withMessage(PluginReturnCode.INCOMPATIBLE, "Changing plugin domain requires a new identity");
                    events.publishEvent(new PluginPublications.Changed(id, action == Action.REGISTER ? null : previous,
                            snapshot, requestId.currentRequestId()));
                }
                var locked = plugins.lock(id).orElse(null);
                checkRevision(locked, action, expected);
                var entity = apply(action, locked, release, snapshot, actor.getName());
                if (locked == null) entities.persist(entity);
                var result = view(entity, List.of(), snapshot == null ? List.of() : dataResources(snapshot));
                String rid = requestId.currentRequestId();
                entities.persist(new PluginOperation(opId, id, actor.getName(), rid, operation, expected,
                        fingerprint, json.writeValueAsString(result)));
                audit.recordResourceSuccess("plugin:" + id, "OSGI_PLUGIN_" + operation, rid, actor);
                events.publishEvent(new PluginPublications.NavigationChanged());
                return result;
            });
            committed = true;
            if (upload != null) catalog.discard(actor, id, version, digest);
            if (action == Action.DISABLE && release != null) cleanup(release);
            return view;
        } finally {
            if (!committed && action == Action.ENABLE) cleanup(release);
        }
    }

    private void checkIdentity(PluginEntity current, PluginRelease release) {
        if (current != null) {
            var previous = releases.findById(current.artifactDigest()).orElseThrow(
                    () -> new SummerException(PluginReturnCode.UNTRUSTED));
            if (!previous.publisher.equals(release.publisher())) throw new SummerException(PluginReturnCode.UNTRUSTED);
        }
        var existing = releases.findByPluginIdAndVersion(release.pluginId(), release.version());
        if (existing.isPresent() && !existing.get().digest.equals(release.artifactDigest()))
            throw SummerException.withMessage(CommonReturnCode.CONFLICT, "Plugin version already bound to other content");
    }

    private static void checkRevision(PluginEntity current, Action action, long expected) {
        boolean absent = current == null || current.status() == PluginStatus.UNINSTALLED;
        if (action == Action.REGISTER && absent && expected == 0) return;
        if (absent || current.revision() != expected || action == Action.REGISTER)
            throw new SummerException(CommonReturnCode.CONFLICT);
        if (current.status() == PluginStatus.ENABLED && action != Action.DISABLE)
            throw SummerException.withMessage(CommonReturnCode.CONFLICT, "Disable and drain the plugin first");
        if (action == Action.ENABLE && current.status() != PluginStatus.REGISTERED && current.status() != PluginStatus.DISABLED)
            throw new SummerException(PluginReturnCode.INCOMPATIBLE);
    }

    private PluginSnapshot prepare(Action action, PluginRelease release) {
        try {
            var snapshot = runtime.prepare(release);
            publications.validate(snapshot);
            if (action == Action.ENABLE) {
                verifyPublished(release, snapshot);
                return snapshot;
            }
            runtime.release(release);
            return snapshot;
        } catch (RuntimeException ex) {
            cleanup(release);
            throw SummerException.withMessage(PluginReturnCode.INCOMPATIBLE, "Plugin preparation failed", ex);
        }
    }

    private void verifyPublished(PluginRelease release, PluginSnapshot snapshot) {
        var stored = releases.findById(release.artifactDigest()).orElseThrow();
        if (!stored.manifest.equals(release.canonical()) || !json.readValue(stored.snapshot, PluginSnapshot.class).equals(snapshot))
            throw new SummerException(PluginReturnCode.INCOMPATIBLE);
    }

    private PluginEntity apply(Action action, PluginEntity current, PluginRelease release,
                               PluginSnapshot snapshot, String actor) {
        if (action == Action.UNINSTALL) {
            current.setStatus(PluginStatus.UNINSTALLED, "Plugin uninstalled");
            return current;
        }
        if (action == Action.DISABLE) {
            current.setStatus(PluginStatus.DISABLED, "Plugin disabled");
            return current;
        }
        if (action == Action.ENABLE) {
            current.setStatus(PluginStatus.ENABLED, "Feature ready on this node");
            runtime.activate(revision(current));
            return current;
        }
        if (!releases.existsById(release.artifactDigest())) {
            entities.persist(new PluginReleaseEntity(release, json.writeValueAsString(snapshot)));
        } else {
            verifyPublished(release, snapshot);
        }
        if (current == null) {
            current = new PluginEntity(release, actor);
        } else {
            current.reinstall(release, actor);
        }
        current.displayName(snapshot.displayName());
        return current;
    }

    private void cleanup(PluginRelease release) {
        if (runtime == null) return;
        try {
            runtime.release(release);
            pendingCleanup.remove(release.pluginId(), release);
        }
        catch (RuntimeException e) {
            pendingCleanup.put(release.pluginId(), release);
            LOG.warn("Plugin {} {} could not drain or unload ({})",
                    release.pluginId(), release.version(), e.getClass().getSimpleName());
        }
    }

    private static List<String> dataResources(PluginSnapshot descriptor) {
        return descriptor.dataResources().stream().map(r -> r.id()).toList();
    }

    PluginView view(PluginEntity entity, List<PluginMenu> menus, List<String> dataResources) {
        boolean supported = installed(entity) != null;
        return new PluginView(entity.pluginId(), entity.displayName(), entity.version(), entity.artifactDigest(),
                entity.status(), supported, supported ? entity.diagnostic() : UNSUPPORTED, entity.revision(),
                List.of(), menus, List.of(), "", dataResources, "OSGI");
    }

    Set<String> pendingCleanup() { return Set.copyOf(pendingCleanup.keySet()); }

    boolean ready() {
        return pendingCleanup.isEmpty() && (!catalog.osgiEnabled() || runtime != null);
    }

    PluginCatalogView catalogView(List<PluginEntity> installed) {
        String status = !catalog.osgiEnabled() ? "DISABLED" : runtime == null ? "UNAVAILABLE" : "READY";
        return new PluginCatalogView(status, PluginRuntime.MAX_UPLOAD_BYTES,
                pendingCleanup.keySet().stream().sorted().toList(),
                installed.stream().filter(p -> p.status() == PluginStatus.ENABLED && !problems(p).isEmpty())
                        .map(PluginEntity::pluginId).toList(),
                releaseInfo(installed.stream().map(PluginEntity::artifactDigest).toList()));
    }

    /** Read only the selected releases. No bundle is loaded and no host path is exposed. */
    private Map<String, PluginReleaseInfo> releaseInfo(List<String> digests) {
        if (digests.isEmpty()) return Map.of();
        var result = new HashMap<String, PluginReleaseInfo>();
        for (var stored : releases.findAllById(new HashSet<>(digests))) {
            try {
                var release = PluginRelease.fromCanonical(stored.manifest);
                var snapshot = json.readValue(stored.snapshot, PluginSnapshot.class);
                if (!release.artifactDigest().equals(stored.digest) || !release.pluginId().equals(snapshot.pluginId())
                        || !release.pluginId().equals(stored.pluginId) || !release.publisher().equals(stored.publisher)
                        || !release.version().equals(stored.version)) continue;
                var declaration = json.readTree(snapshot.declaration());
                var dependencies = new ArrayList<PluginBundleView>();
                for (var bundle : release.support())
                    dependencies.add(new PluginBundleView(bundle.symbolicName(), bundle.version(), null));
                new TreeMap<>(release.shared()).forEach((id, bundle) ->
                        dependencies.add(new PluginBundleView(bundle.symbolicName(), bundle.version(), "summer-shared-" + id)));
                result.put(stored.digest, new PluginReleaseInfo(stored.publisher, snapshot.domain(), release.featureName(),
                        new PluginBundleView(release.main().symbolicName(), release.main().version(), null),
                        List.copyOf(dependencies), declaration.path("spiRange").asString(null),
                        declaration.path("uiSdkRange").asString(null), snapshot.pages().size(), snapshot.endpoints().size(),
                        dataResources(snapshot)));
            } catch (IllegalArgumentException | tools.jackson.core.JacksonException invalid) {
                LOG.warn("Invalid stored plugin metadata for {} {}", stored.pluginId, stored.version);
            }
        }
        return result;
    }

    private PluginView readReceipt(PluginOperation operation) {
        var result = json.readTree(operation.result);
        // Historical approval never established Spring MVC compatibility. Preserve the original receipt.
        if (result instanceof tools.jackson.databind.node.ObjectNode object && object.has("trusted")) {
            object.remove("trusted");
            if (!object.has("compatible")) object.put("compatible", false);
        }
        return json.treeToValue(result, PluginView.class);
    }

    PluginHistoryPage history(String pluginId, int page, int size) {
        var request = org.springframework.data.domain.PageRequest.of(page, size,
                org.springframework.data.domain.Sort.by("createdAt", "id").descending());
        var records = pluginId == null ? operations.findAll(request) : operations.findByPluginId(pluginId, request);
        var items = records.stream().map(row -> {
            var result = readReceipt(row);
            return new PluginHistoryItem(row.pluginId, row.action, row.actor, row.createdAt,
                    result.version(), result.status(), result.revision(), row.requestId, result.displayName(),
                    result.artifactDigest());
        }).toList();
        return new PluginHistoryPage(items, records.getTotalElements(),
                releaseInfo(items.stream().map(PluginHistoryItem::artifactDigest).toList()));
    }

    List<String> problems(PluginEntity entity) {
        return problems(entity, installed(entity));
    }

    private List<String> problems(PluginEntity entity, PluginRelease release) {
        var problems = new ArrayList<String>();
        if (pendingCleanup.containsKey(entity.pluginId())) problems.add("Previous feature still draining or unloading");
        if (entity.status() == PluginStatus.INCOMPATIBLE) problems.add("Incompatible plugin release");
        if (release == null) problems.add(UNSUPPORTED);
        if (runtime == null) problems.add("OSGi runtime unavailable");
        else if (release != null && entity.status() == PluginStatus.ENABLED && !runtime.ready(revision(entity)))
            problems.add("Plugin is not ready on this node");
        return List.copyOf(problems);
    }

    PluginDiagnosticView diagnostic(PluginEntity entity) {
        var release = installed(entity);
        var problems = problems(entity, release);
        var entry = publications.entries().stream().filter(e -> e.id().equals(entity.pluginId())).findFirst().orElseThrow();
        String detail = !problems.isEmpty() ? problems.getFirst() : release.featureName() + "/" + release.version()
                + " · " + release.artifacts().size() + " Bundle(s) · " + entity.diagnostic();
        return new PluginDiagnosticView(entity.pluginId(), entity.version(), problems.isEmpty(),
                entity.status(), detail, problems, entity.revision(), entry.publisher(), entry.domain(),
                entry.pages().keySet().stream().sorted().map(entry::menuId).toList(),
                endpointViews(entry.operations()),
                entity.installId(), entity.registeredBy(), entity.createdAt(), entity.updatedAt(),
                runtime == null ? null : runtime.mainBundle(revision(entity)).orElse(null), catalog.database(entry.snapshot()),
                configurationReads(entry.snapshot()), details(entry.snapshot()), taskTypes(entry.snapshot()), businessAudits.inspect(entry));
    }

    // Only the release pinned to this installation can be restored. A preview cannot replace it.
    private PluginRelease installed(PluginEntity entity) {
        var row = releases.findById(entity.artifactDigest()).orElse(null);
        if (row == null) return null;
        try {
            var release = PluginRelease.fromCanonical(row.manifest);
            if (!release.artifactDigest().equals(entity.artifactDigest()) || !entity.pluginId().equals(release.pluginId())
                    || !entity.version().equals(release.version()) || !row.pluginId.equals(release.pluginId())
                    || !row.publisher.equals(release.publisher()) || !row.version.equals(release.version())) return null;
            var snapshot = json.readValue(row.snapshot, PluginSnapshot.class);
            return release.pluginId().equals(snapshot.pluginId()) && snapshot.hasSupportedHandlers() ? release : null;
        } catch (IllegalArgumentException | tools.jackson.core.JacksonException invalid) {
            return null;
        }
    }

    private static PluginRuntime.Revision revision(PluginEntity entity) {
        return new PluginRuntime.Revision(entity.pluginId(), entity.artifactDigest(), entity.revision());
    }

    private String hash(String... fields) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(json.writeValueAsString(fields).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
