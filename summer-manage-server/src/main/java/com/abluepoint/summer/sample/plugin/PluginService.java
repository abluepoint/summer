package com.abluepoint.summer.sample.plugin;

import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.plugin.api.PluginRuntime;
import com.abluepoint.summer.sample.catalog.PublishedDictionaryOptions;
import com.abluepoint.summer.sample.plugin.OsgiPluginOperations.Action;
import com.abluepoint.summer.sample.resource.BusinessResourceAccess;
import com.abluepoint.summer.sample.resource.ManagedMenuOperations;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class PluginService {
    private static final String WRITE = "platform.plugins.write";
    private final PluginRepository repository;
    private final PluginCatalog catalog;
    private final OsgiPluginOperations osgi;
    private final BusinessResourceAccess business;
    private final ManagedMenuOperations menus;
    private final PluginDataSources dataSources;

    PluginService(PluginRepository repository, PluginCatalog catalog, OsgiPluginOperations osgi,
                  BusinessResourceAccess business, ManagedMenuOperations menus, PluginDataSources dataSources) {
        this.repository = repository;
        this.catalog = catalog;
        this.osgi = osgi;
        this.business = business;
        this.menus = menus;
        this.dataSources = dataSources;
    }

    PluginDataSources.Page dataSources(Authentication actor) {
        requirePlatform(actor, "platform.plugins.read");
        return dataSources.list(osgi.pendingCleanup(), catalog.releases(Map.of()));
    }

    PluginDataSources.Check checkDataSource(PluginDataSources.Input input, Authentication actor) {
        requirePlatform(actor, WRITE);
        return dataSources.check(input);
    }

    PluginDataSources.View changeDataSource(String id, PluginDataSources.Input input, Authentication actor) {
        requirePlatform(actor, WRITE);
        synchronized (osgi) {
            if (dataSources.mode(id).isPresent()) osgi.requireDelivered(id);
            return dataSources.change(id, input, actor, () -> requirePlatform(actor, WRITE),
                    osgi.pendingCleanup().contains(id));
        }
    }

    @Transactional(readOnly = true)
    public boolean pluginsReady() {
        return osgi.ready() && repository.findAll().stream().allMatch(entity ->
                entity.status() != PluginStatus.INCOMPATIBLE &&
                (entity.status() != PluginStatus.ENABLED || osgi.problems(entity).isEmpty()));
    }

    @Transactional(readOnly = true)
    PluginPage platformList(Authentication authentication) {
        requirePlatform(authentication, "platform.plugins.read");
        var installed = repository.findAllByOrderByPluginIdAsc().stream()
                .filter(p -> p.status() != PluginStatus.UNINSTALLED).toList();
        var catalog = osgi.catalogView(installed);
        return page(installed.stream().map(entity -> {
            var info = catalog.releases().get(entity.artifactDigest());
            return osgi.view(entity, List.of(), info == null ? List.of() : info.dataResources());
        }).toList(), catalog);
    }

    @Transactional(readOnly = true)
    PluginHistoryPage history(String pluginId, int page, int size, Authentication authentication) {
        requirePlatform(authentication, "platform.plugins.read");
        if ((long) page * size > Integer.MAX_VALUE)
            throw SummerException.withMessage(PluginReturnCode.INVALID, "Plugin history offset is too large");
        return osgi.history(pluginId, page, size);
    }

    PluginPackageView inspectPackage(MultipartFile file, Authentication authentication) {
        requirePlatform(authentication, WRITE);
        if (file == null || file.isEmpty() || file.getSize() > PluginRuntime.MAX_UPLOAD_BYTES)
            throw new SummerException(PluginReturnCode.INVALID);
        try (var input = file.getInputStream()) {
            return osgi.inspectPackage(input);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException("Cannot read plugin upload", e);
        }
    }

    PluginView register(PluginRegisterRequest request, Authentication authentication) {
        requirePlatform(authentication, WRITE);
        if (request == null || request.pluginId() == null || !request.pluginId().matches("[a-z][a-z0-9-]{2,119}")
                || blank(request.version()) || blank(request.artifactDigest())) {
            throw SummerException.withMessage(PluginReturnCode.INVALID, "pluginId, version and artifactDigest are required");
        }
        if (catalog.approved(request.pluginId(), request.version(), request.artifactDigest()) == null)
            throw SummerException.withMessage(PluginReturnCode.UNTRUSTED, "Plugin artifact is not in the trusted catalog");
        return change(Action.REGISTER, request.pluginId(), request.version(), request.artifactDigest(), authentication);
    }

    PluginView enable(String pluginId, Authentication authentication) {
        requirePlatform(authentication, WRITE);
        return change(Action.ENABLE, pluginId, null, null, authentication);
    }

    PluginView disable(String pluginId, Authentication authentication) {
        requirePlatform(authentication, WRITE);
        return change(Action.DISABLE, pluginId, null, null, authentication);
    }

    PluginView uninstall(String pluginId, Authentication authentication) {
        requirePlatform(authentication, WRITE);
        return change(Action.UNINSTALL, pluginId, null, null, authentication);
    }

    PluginPreflightView preflight(String pluginId, PluginPreflightRequest request, Authentication authentication) {
        requirePlatform(authentication, WRITE);
        return osgi.preflight(pluginId, request, authentication);
    }

    PluginJournalView retryAudit(String pluginId, Authentication authentication) {
        requirePlatform(authentication, WRITE);
        return osgi.retryAudit(pluginId);
    }

    PluginView upgrade(String pluginId, PluginUpgradeRequest request, Authentication authentication) {
        requirePlatform(authentication, WRITE);
        if (request == null || blank(request.version()) || blank(request.artifactDigest()))
            throw SummerException.withMessage(PluginReturnCode.INVALID, "version and artifactDigest are required");
        return osgi.change(Action.UPGRADE, pluginId, request.version(), request.artifactDigest(),
                request.planDigest(), authentication, () -> {
                    requirePlatform(authentication, WRITE);
                    if (request.planDigest() != null && !business.requireHttp(Domain.platform(), authentication,
                            "POST", "/api/v1/platform/plugins/{pluginId}:preflight", WRITE))
                        throw new AccessDeniedException("Plugin schema preflight permission required");
                });
    }

    private PluginView change(Action action, String id, String version, String digest, Authentication actor) {
        return osgi.change(action, id, version, digest, null, actor, () -> requirePlatform(actor, WRITE));
    }

    @Transactional(readOnly = true)
    PluginDiagnosticView diagnostic(String pluginId, Authentication authentication) {
        requirePlatform(authentication, "platform.plugins.read");
        return osgi.diagnostic(repository.findById(pluginId).filter(p -> p.status() != PluginStatus.UNINSTALLED).orElseThrow(() ->
                SummerException.withMessage(PluginReturnCode.UNTRUSTED, "Plugin must be registered before lifecycle actions")));
    }

    /** A tenant sees only current OSGi pages for which navigation has already granted page access. */
    @Transactional(readOnly = true)
    PluginPage enterpriseList(String enterpriseId, Authentication authentication) {
        var domain = Domain.tenant(enterpriseId);
        if (!business.requirePreservingDenial(domain, authentication, "Plugin capability denied", "enterprise.plugins.read"))
            throw new AccessDeniedException("Managed tenant required");
        var enabled = new HashMap<String, PluginEntity>();
        for (var entity : repository.findAllByOrderByPluginIdAsc())
            if (entity.status() == PluginStatus.ENABLED) enabled.put(entity.pluginId(), entity);
        if (enabled.isEmpty()) return page(List.of(), null);
        Map<String, List<PluginMenu>> visible = new java.util.TreeMap<>();
        for (var item : (List<?>) menus.visible(domain, authentication).get("items")) {
            if (!(item instanceof Map<?, ?> row) || !Boolean.TRUE.equals(row.get("pageEligible"))
                    || Boolean.TRUE.equals(row.get("navOnly")) || !PublishedDictionaryOptions.isWebClient(row.get("clientCode"))
                    || !(row.get("pluginPage") instanceof Map<?, ?> page) || !"TENANT".equals(page.get("domain"))) continue;
            var entity = enabled.get(page.get("pluginId"));
            if (entity == null || !entity.installId().equals(page.get("installId"))
                    || !Long.valueOf(entity.revision()).equals(page.get("revision"))) continue;
            visible.computeIfAbsent(entity.pluginId(), ignored -> new ArrayList<>())
                    .add(new PluginMenu((String)row.get("menuId"), (String)row.get("path"), (String)row.get("titleKey"), null));
        }
        return page(visible.entrySet().stream()
                .map(entry -> osgi.view(enabled.get(entry.getKey()), List.copyOf(entry.getValue()), List.of())).toList(), null);
    }

    private static PluginPage page(List<PluginView> items, PluginCatalogView catalog) {
        return new PluginPage(items, items.stream().mapToLong(PluginView::revision).max().orElse(0), catalog);
    }

    private void requirePlatform(Authentication authentication, String capability) {
        if (business.requirePreservingDenial(Domain.platform(), authentication, "Platform plugin capability denied", capability))
            return;
        if (!(authentication instanceof JwtAuthenticationToken jwt)
                || !(jwt.getToken().getClaims().get("platform_capabilities") instanceof Collection<?> claims)
                || !claims.contains(capability)
                || jwt.getAuthorities().stream().noneMatch(a -> ("SCOPE_" + capability).equals(a.getAuthority())))
            throw new AccessDeniedException("Platform plugin capability denied");
    }

    private static boolean blank(String value) { return value == null || value.isBlank(); }
}
