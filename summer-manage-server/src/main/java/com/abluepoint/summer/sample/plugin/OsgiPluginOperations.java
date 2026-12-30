package com.abluepoint.summer.sample.plugin;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.mvc.request.RequestIdAccessor;
import com.abluepoint.summer.plugin.api.PluginRelease;
import com.abluepoint.summer.plugin.api.PluginRuntime;
import com.abluepoint.summer.plugin.api.PluginSnapshot;
import com.abluepoint.summer.plugin.spring.api.PluginDatabase;
import com.abluepoint.summer.plugin.spring.api.PluginSchema;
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
    enum Action { REGISTER, ENABLE, DISABLE, UPGRADE, UNINSTALL }

    private final PluginRepository plugins;
    private final EntityManager entities;
    private final PluginPublications publications;
    private final ApplicationEventPublisher events;
    private final PluginReleases releases;
    private final PluginOperations operations;
    private final PluginCatalog catalog;
    private final PluginDataSources dataSources;
    private final ReviewedPluginOwnership ownership;
    private final PluginAuditDelivery businessAudits;
    private final ObjectProvider<PluginRuntime> runtimes;
    private final CustomerAuditService audit;
    private final RequestIdAccessor requestId;
    private final HttpServletRequest request;
    private final TransactionTemplate transactions;
    private final JsonMapper json;
    private volatile PluginRuntime runtime;
    // A failed version change can leave its candidate (not the recorded version) draining.
    private final Map<String, PluginRelease> pendingCleanup = new java.util.concurrent.ConcurrentHashMap<>();

    OsgiPluginOperations(PluginRepository plugins, PluginReleases releases, PluginOperations operations,
                         PluginCatalog catalog, ObjectProvider<PluginRuntime> runtimes, CustomerAuditService audit,
                         RequestIdAccessor requestId, HttpServletRequest request, TransactionTemplate transactions,
                         JsonMapper json, EntityManager entities, PluginPublications publications,
                         ApplicationEventPublisher events, PluginDataSources dataSources, ReviewedPluginOwnership ownership,
                         PluginAuditDelivery businessAudits) {
        this.businessAudits = businessAudits;
        this.dataSources = dataSources;
        this.ownership = ownership;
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
            var release = approved(entity);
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

    PluginPackageView inspectPackage(java.io.InputStream input) {
        if (runtime == null) throw new SummerException(PluginReturnCode.INCOMPATIBLE);
        PluginRuntime.Upload upload;
        try {
            upload = runtime.inspectUpload(input, catalog.approvedReleases());
        } catch (IllegalArgumentException invalid) {
            throw SummerException.withMessage(PluginReturnCode.INVALID, "Invalid Summer plugin package", invalid);
        }
        var snapshot = upload.snapshot();
        var declaration = json.readTree(snapshot.declaration());
        var menus = publications.pages(snapshot).entrySet().stream().map(page -> new PluginPackageMenu(
                "plugins/" + snapshot.pluginId() + "/" + page.getKey(),
                page.getValue().path("titleKey").asString(snapshot.displayName()),
                page.getValue().path("clientCode").asString(PublishedDictionaryOptions.WEB_CLIENT))).toList();
        var endpoints = endpointViews(publications.declaredOperations(snapshot));
        var installed = plugins.findById(snapshot.pluginId()).filter(p -> p.status() != PluginStatus.UNINSTALLED);
        var release = upload.approved();
        return new PluginPackageView(snapshot.pluginId(), snapshot.displayName(), upload.main().version(),
                snapshot.domain(), upload.main().symbolicName(), upload.name(), upload.vendor(), upload.description(),
                declaration.path("spiRange").asString(null), declaration.path("uiSdkRange").asString(null),
                upload.main().sha256(), release == null ? null : release.publisher(),
                release == null ? null : release.artifactDigest(), installed.map(PluginEntity::version).orElse(null),
                menus, endpoints, catalog.database(snapshot), configurationReads(snapshot));
    }

    private static List<PluginConfigurationReadView> configurationReads(PluginSnapshot snapshot) {
        return snapshot.configurationReads().entrySet().stream().sorted(Map.Entry.comparingByKey())
                .map(e -> new PluginConfigurationReadView(e.getKey(),
                        e.getValue().dictionaries().stream().sorted().toList(),
                        e.getValue().parameters().stream().sorted().toList())).toList();
    }

    private static List<PluginEndpointView> endpointViews(Map<String, PluginPublications.Operation> operations) {
        return operations.values().stream().sorted(Comparator.comparing(PluginPublications.Operation::id))
                .map(op -> new PluginEndpointView(op.method(), op.pattern().getPatternString())).toList();
    }

    private record Upgrade(PluginPreflightView view, PluginDatabase database, PluginSnapshot previous,
                           PluginSnapshot target, PluginSchema.Plan plan) {}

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

    synchronized PluginPreflightView preflight(String id, PluginPreflightRequest input, Authentication actor) {
        var current = plugins.findById(id).orElse(null);
        checkRevision(current, Action.UPGRADE, requestedRevision());
        var release = catalog.approved(id, input.version(), input.artifactDigest());
        if (release == null) throw new SummerException(PluginReturnCode.UNTRUSTED);
        if (runtime == null || pendingCleanup.containsKey(id) || release.compareVersionTo(current.version()) <= 0)
            throw new SummerException(CommonReturnCode.CONFLICT);
        checkIdentity(current, release);
        return plan(current, release, inspectCandidate(release), actor).view();
    }

    private PluginSnapshot inspectCandidate(PluginRelease release) {
        try {
            var snapshot = runtime.inspect(release);
            publications.declaredOperations(snapshot);
            publications.pages(snapshot);
            return snapshot;
        } catch (IllegalArgumentException | IllegalStateException unavailable) {
            throw SummerException.withMessage(PluginReturnCode.INCOMPATIBLE, "Cannot inspect release", unavailable);
        }
    }

    private Upgrade plan(PluginEntity current, PluginRelease release, PluginSnapshot target, Authentication actor) {
        var previous = json.readValue(releases.findById(current.artifactDigest()).orElseThrow().snapshot, PluginSnapshot.class);
        var binding = dataSources.resolveCurrent(current.pluginId());
        try {
            var plan = PluginSchema.inspect(binding.database(), previous, target, ownership::resolve);
            var digest = plan.executable() ? hash(actor.getName(), current.installId(), "" + current.revision(),
                    current.artifactDigest(), release.artifactDigest(), "" + binding.revision(),
                    json.writeValueAsString(plan)) : null;
            var view = new PluginPreflightView(release.version(), current.revision(), binding.revision(),
                    binding.database().namespace().mode().name(), plan.tables(), plan.steps(), plan.problem(), digest);
            return new Upgrade(view, binding.database(), previous, target, plan);
        } catch (IllegalArgumentException | IllegalStateException failure) {
            throw SummerException.withMessage(PluginReturnCode.INCOMPATIBLE, "Cannot inspect plugin storage", failure);
        }
    }

    private void migrate(PluginEntity current, PluginRelease release, String planDigest, Authentication actor,
                         Runnable reauthorize) {
        var target = inspectCandidate(release);
        if (!target.versionedData() && planDigest == null) return;
        if (planDigest == null)
            throw SummerException.withMessage(CommonReturnCode.CONFLICT, "请先预检插件数据结构");
        reauthorize.run();
        var candidate = plan(current, release, target, actor);
        if (!planDigest.equals(candidate.view().planDigest()))
            throw SummerException.withMessage(CommonReturnCode.CONFLICT, "结构或绑定已变化，请重新预检");
        reauthorize.run();
        try {
            PluginSchema.apply(candidate.database(), candidate.previous(), candidate.target(), candidate.plan(), ownership::resolve);
        } catch (IllegalStateException failure) {
            throw SummerException.withMessage(PluginReturnCode.INCOMPATIBLE,
                    "结构升级未完成，插件保持停用。请重新预检后重试", failure);
        }
    }

    private long requestedRevision() {
        String condition = request.getHeader("If-Match");
        if (condition == null || !condition.matches("\"[0-9]{1,18}\"")
                || Collections.list(request.getHeaders("If-Match")).size() != 1)
            throw SummerException.withMessage(PluginReturnCode.INVALID, "If-Match must contain the quoted plugin revision");
        return Long.parseLong(condition.substring(1, condition.length() - 1));
    }

    synchronized PluginView change(Action action, String id, String version, String digest, String planDigest, Authentication actor,
                                   Runnable reauthorize) {
        String key = request.getHeader("Idempotency-Key");
        IdempotencyKey.require(key, 128);
        String condition = request.getHeader("If-Match");
        long expected = requestedRevision();
        String opId = hash(actor.getName(), key);
        if (planDigest != null) reauthorize.run();
        String fingerprint = planDigest == null ? hash(action.name(), id, condition, version, digest)
                : hash(action.name(), id, condition, version, digest, planDigest);
        var receipt = operations.findById(opId).orElse(null);
        if (receipt != null) {
            if (!receipt.fingerprint.equals(fingerprint)) throw new SummerException(CommonReturnCode.IDEMPOTENCY_CONFLICT);
            return json.readValue(receipt.result, PluginView.class);
        }

        var current = plugins.findById(id).orElse(null);
        checkRevision(current, action, expected);
        var pending = pendingCleanup.get(id);
        if (pending != null && action == Action.REGISTER) cleanup(pending);
        if (pendingCleanup.containsKey(id) && action != Action.DISABLE)
            throw SummerException.withMessage(CommonReturnCode.CONFLICT, "Previous feature still draining or unloading");
        var release = switch (action) {
            case REGISTER, UPGRADE -> catalog.approved(id, version, digest);
            case DISABLE -> pending != null ? pending : approved(current);
            case ENABLE, UNINSTALL -> approved(current);
        };
        boolean withdrawing = action == Action.DISABLE || action == Action.UNINSTALL;
        if (!withdrawing) {
            if (release == null) throw new SummerException(PluginReturnCode.UNTRUSTED);
            if (runtime == null) throw SummerException.withMessage(PluginReturnCode.INCOMPATIBLE, "OSGi runtime unavailable");
            checkIdentity(current, release);
        }
        String operation = action == Action.UPGRADE ? PluginCatalog.change(release, current.version()) : action.name();
        if ("CURRENT".equals(operation))
            throw SummerException.withMessage(CommonReturnCode.CONFLICT, "Plugin version is already installed");
        if (action == Action.UPGRADE || action == Action.UNINSTALL) requireDelivered(id);
        if ("UPGRADE".equals(operation)) migrate(current, release, planDigest, actor, reauthorize);
        else if (planDigest != null) throw new SummerException(PluginReturnCode.INVALID);
        // Withdrawal must still work if the catalog was revoked or the runtime is offline.
        PluginSnapshot snapshot = withdrawing ? null : prepare(action, release);
        boolean committed = false;
        try {
            PluginView view = transactions.execute(tx -> {
                reauthorize.run();
                if (action == Action.REGISTER || action == Action.UPGRADE || action == Action.UNINSTALL) {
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
            current = new PluginEntity(release.pluginId(), release.version(), release.artifactDigest(),
                    PluginStatus.REGISTERED, true, "Feature verified", actor);
        } else if (action == Action.REGISTER) {
            current.reinstall(release, actor);
        } else {
            current.update(release.version(), release.artifactDigest(), PluginStatus.DISABLED, true,
                    "Feature verified, waiting for enable", actor);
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
        return new PluginView(entity.pluginId(), entity.displayName(), entity.version(), entity.artifactDigest(),
                entity.status(), approved(entity) != null, entity.diagnostic(), entity.revision(),
                List.of(), menus, List.of(), "", dataResources, "OSGI");
    }

    Set<String> pendingCleanup() { return Set.copyOf(pendingCleanup.keySet()); }

    boolean ready() {
        return pendingCleanup.isEmpty() && (!catalog.osgiEnabled() || runtime != null);
    }

    PluginCatalogView catalogView(List<PluginEntity> installed) {
        var versions = new HashMap<String, String>();
        for (var plugin : installed) versions.put(plugin.pluginId(), plugin.version());
        String status = !catalog.osgiEnabled() ? "DISABLED" : runtime == null ? "UNAVAILABLE" : "READY";
        return new PluginCatalogView(status, PluginRuntime.MAX_UPLOAD_BYTES, catalog.releases(versions),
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

    PluginHistoryPage history(String pluginId, int page, int size) {
        var request = org.springframework.data.domain.PageRequest.of(page, size,
                org.springframework.data.domain.Sort.by("createdAt", "id").descending());
        var records = pluginId == null ? operations.findAll(request) : operations.findByPluginId(pluginId, request);
        var items = records.stream().map(row -> {
            var result = json.readValue(row.result, PluginView.class);
            return new PluginHistoryItem(row.pluginId, row.action, row.actor, row.createdAt,
                    result.version(), result.status(), result.revision(), row.requestId, result.displayName(),
                    result.artifactDigest());
        }).toList();
        return new PluginHistoryPage(items, records.getTotalElements(),
                releaseInfo(items.stream().map(PluginHistoryItem::artifactDigest).toList()));
    }

    List<String> problems(PluginEntity entity) {
        var release = approved(entity);
        var problems = new ArrayList<String>();
        if (pendingCleanup.containsKey(entity.pluginId())) problems.add("Previous feature still draining or unloading");
        if (entity.status() == PluginStatus.INCOMPATIBLE) problems.add("Incompatible plugin release");
        if (release == null) problems.add("Release absent from trusted catalog");
        if (runtime == null) problems.add("OSGi runtime unavailable");
        else if (entity.status() == PluginStatus.ENABLED && !runtime.ready(revision(entity)))
            problems.add("Feature or endpoint service not ready on this node");
        return List.copyOf(problems);
    }

    PluginDiagnosticView diagnostic(PluginEntity entity) {
        var problems = problems(entity);
        var release = approved(entity);
        var entry = publications.entries().stream().filter(e -> e.id().equals(entity.pluginId())).findFirst().orElseThrow();
        String detail = release == null ? entity.diagnostic() : release.featureName() + "/" + release.version()
                + " · " + release.artifacts().size() + " Bundle(s) · " + entity.diagnostic();
        return new PluginDiagnosticView(entity.pluginId(), entity.version(), release != null, problems.isEmpty(),
                entity.status(), detail, problems, entity.revision(), entry.publisher(), entry.domain(),
                entry.pages().keySet().stream().sorted().map(entry::menuId).toList(),
                endpointViews(entry.operations()),
                entity.installId(), entity.registeredBy(), entity.createdAt(), entity.updatedAt(),
                runtime == null ? null : runtime.mainBundle(revision(entity)).orElse(null), catalog.database(entry.snapshot()),
                configurationReads(entry.snapshot()), businessAudits.inspect(entry));
    }

    private PluginRelease approved(PluginEntity entity) {
        return entity.trusted() ? catalog.approved(entity.pluginId(), entity.version(), entity.artifactDigest()) : null;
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
