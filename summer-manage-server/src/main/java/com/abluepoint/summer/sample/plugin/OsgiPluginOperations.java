package com.abluepoint.summer.sample.plugin;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.mvc.request.RequestIdAccessor;
import com.abluepoint.summer.plugin.api.PluginRelease;
import com.abluepoint.summer.plugin.api.PluginRuntime;
import com.abluepoint.summer.plugin.api.PluginSnapshot;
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
    enum Action { REGISTER, ENABLE, DISABLE, UPGRADE }

    private final PluginRepository plugins;
    private final EntityManager entities;
    private final PluginPublications publications;
    private final ApplicationEventPublisher events;
    private final PluginReleases releases;
    private final PluginOperations operations;
    private final PluginCatalog catalog;
    private final ObjectProvider<PluginRuntime> runtimes;
    private final CustomerAuditService audit;
    private final RequestIdAccessor requestId;
    private final HttpServletRequest request;
    private final TransactionTemplate transactions;
    private final JsonMapper json;
    private volatile PluginRuntime runtime;
    private final Set<String> pendingCleanup = java.util.concurrent.ConcurrentHashMap.newKeySet();

    OsgiPluginOperations(PluginRepository plugins, PluginReleases releases, PluginOperations operations,
                         PluginCatalog catalog, ObjectProvider<PluginRuntime> runtimes, CustomerAuditService audit,
                         RequestIdAccessor requestId, HttpServletRequest request, TransactionTemplate transactions,
                         JsonMapper json, EntityManager entities, PluginPublications publications,
                         ApplicationEventPublisher events) {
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

    synchronized PluginView change(Action action, String id, String version, String digest, Authentication actor,
                                   Runnable reauthorize) {
        String key = request.getHeader("Idempotency-Key");
        IdempotencyKey.require(key, 128);
        String condition = request.getHeader("If-Match");
        if (condition == null || !condition.matches("\"[0-9]{1,18}\""))
            throw SummerException.withMessage(PluginReturnCode.INVALID, "If-Match must contain the quoted plugin revision");
        long expected = Long.parseLong(condition.substring(1, condition.length() - 1));
        String opId = hash(actor.getName(), key);
        String fingerprint = hash(action.name(), id, condition, version, digest);
        var receipt = operations.findById(opId).orElse(null);
        if (receipt != null) {
            if (!receipt.fingerprint.equals(fingerprint)) throw new SummerException(CommonReturnCode.IDEMPOTENCY_CONFLICT);
            return json.readValue(receipt.result, PluginView.class);
        }

        var current = plugins.findById(id).orElse(null);
        checkRevision(current, action, expected);
        var release = switch (action) {
            case REGISTER, UPGRADE -> catalog.approved(id, version, digest);
            case ENABLE, DISABLE -> approved(current);
        };
        if (action != Action.DISABLE) {
            if (release == null) throw new SummerException(PluginReturnCode.UNTRUSTED);
            if (runtime == null) throw SummerException.withMessage(PluginReturnCode.INCOMPATIBLE, "OSGi runtime unavailable");
            checkIdentity(current, release);
        }
        // A disabled plugin can always be withdrawn, even if the trusted catalog was revoked.
        PluginSnapshot snapshot = action == Action.DISABLE ? null : prepare(action, release);
        boolean committed = false;
        try {
            PluginView view = transactions.execute(tx -> {
                reauthorize.run();
                if (action == Action.REGISTER || action == Action.UPGRADE) {
                    PluginSnapshot previous = current == null ? null : json.readValue(
                            releases.findById(current.artifactDigest()).orElseThrow().snapshot, PluginSnapshot.class);
                    events.publishEvent(new PluginPublications.Changed(id, previous, snapshot, requestId.currentRequestId()));
                }
                var locked = plugins.lock(id).orElse(null);
                checkRevision(locked, action, expected);
                var entity = apply(action, locked, release, snapshot, actor.getName());
                if (action == Action.REGISTER) entities.persist(entity);
                var result = view(entity);
                String rid = requestId.currentRequestId();
                entities.persist(new PluginOperation(opId, id, actor.getName(), rid, action.name(), expected,
                        fingerprint, json.writeValueAsString(result)));
                audit.recordResourceSuccess("plugin:" + id, "OSGI_PLUGIN_" + action, rid, actor);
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
        if (action == Action.REGISTER && current == null && expected == 0) return;
        if (current == null || current.revision() != expected || action == Action.REGISTER)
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
            pendingCleanup.remove(release.pluginId());
        }
        catch (RuntimeException e) {
            pendingCleanup.add(release.pluginId());
            LOG.warn("Plugin {} {} could not drain or unload ({})",
                    release.pluginId(), release.version(), e.getClass().getSimpleName());
        }
    }

    PluginView view(PluginEntity entity) {
        return view(entity, List.of());
    }

    PluginView view(PluginEntity entity, List<PluginMenu> menus) {
        return new PluginView(entity.pluginId(), entity.displayName(), entity.version(), entity.artifactDigest(),
                entity.status(), approved(entity) != null, entity.diagnostic(), entity.revision(),
                List.of(), menus, List.of(), "", List.of(), "OSGI");
    }

    boolean ready() {
        return pendingCleanup.isEmpty() && (!catalog.osgiEnabled() || runtime != null);
    }

    PluginDiagnosticView diagnostic(PluginEntity entity) {
        var release = approved(entity);
        var problems = new ArrayList<String>();
        if (pendingCleanup.contains(entity.pluginId())) problems.add("Previous feature still draining or unloading");
        if (release == null) problems.add("Release absent from trusted catalog");
        if (runtime == null) problems.add("OSGi runtime unavailable");
        else if (entity.status() == PluginStatus.ENABLED && !runtime.ready(revision(entity)))
            problems.add("Feature or endpoint service not ready on this node");
        String detail = release == null ? entity.diagnostic() : release.featureName() + "/" + release.version()
                + " · " + release.artifacts().size() + " Bundle(s) · " + entity.diagnostic();
        return new PluginDiagnosticView(entity.pluginId(), entity.version(), release != null, problems.isEmpty(),
                entity.status(), detail, List.copyOf(problems));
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
