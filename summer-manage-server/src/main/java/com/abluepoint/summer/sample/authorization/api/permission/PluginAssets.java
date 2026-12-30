package com.abluepoint.summer.sample.authorization.api.permission;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.api.RawResponse;
import com.abluepoint.summer.plugin.api.PluginRuntime;
import com.abluepoint.summer.sample.authorization.application.permission.ManagedConsumerAccess;
import com.abluepoint.summer.sample.authorization.application.permission.MenuNavigationService;
import com.abluepoint.summer.sample.authorization.infrastructure.permission.PluginHandlerMapping;
import com.abluepoint.summer.sample.catalog.PublishedDictionaryOptions;
import com.abluepoint.summer.sample.resource.PluginPublications;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import org.springframework.http.*;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
public class PluginAssets {
    public static final String SUFFIX = "/plugin-ui/{pluginId}/{installId}/{revision}/{pageId}/{asset}";
    public static final String TENANT = "/api/v1/enterprises/{enterpriseId}" + SUFFIX;
    public static final String PLATFORM = "/api/v1/platform" + SUFFIX;
    private final MenuNavigationService menus;
    private final PluginPublications plugins;

    PluginAssets(MenuNavigationService menus, PluginPublications plugins) {
        this.menus = menus;
        this.plugins = plugins;
    }

    @GetMapping({TENANT, PLATFORM}) @RawResponse
    @Field(param="enterpriseId",style="requestTextStyle",required=false)
    @Field(param="pluginId",style="requestTextStyle")
    @Field(param="installId",style="requestTextStyle")
    @Field(param="revision",style="pluginVersion")
    @Field(param="pageId",style="requestTextStyle")
    @Field(param="asset",style="requestTextStyle")
    public ResponseEntity<byte[]> asset(@PathVariable(required=false) String enterpriseId, @PathVariable String pluginId,
            @PathVariable String installId, @PathVariable long revision, @PathVariable String pageId,
            @PathVariable String asset, Authentication actor, HttpServletRequest request) {
        if (!"GET".equals(request.getMethod()) || !request.getParameterMap().isEmpty()) throw denied();
        var domain = enterpriseId == null ? Domain.platform() : Domain.tenant(enterpriseId);
        if (enterpriseId != null) PluginHandlerMapping.checkTenant(request,enterpriseId);
        if (!ManagedConsumerAccess.delegated(actor, enterpriseId == null ? "platform.plugins.read" : "enterprise.plugins.read"))
            throw denied();
        var entry = plugins.entries().stream().filter(e -> e.id().equals(pluginId) && e.domain().equals(domain.kind())
                && e.installId().equals(installId) && e.revision().revision() == revision).findFirst().orElseThrow(PluginAssets::denied);
        var page = entry.snapshot().pages().get(pageId);
        if (page == null || !("module".equals(asset) || "style".equals(asset) && page.styleDigest() != null)) throw denied();
        var visible = (List<?>)menus.visible(domain, actor, PublishedDictionaryOptions.WEB_CLIENT,
                PublishedDictionaryOptions.WEB_BUSINESS_CLIENT).get("items");
        if (visible.stream().noneMatch(i -> i instanceof Map<?,?> item && entry.menuId(pageId).equals(item.get("menuId"))
                && Boolean.TRUE.equals(item.get("pageEligible")) && entry.metadata(pageId).equals(item.get("pluginPage")))) throw denied();
        boolean module = "module".equals(asset);
        var bytes = plugins.current(entry).asset(entry.revision(),pageId,
                module ? PluginRuntime.Asset.MODULE : PluginRuntime.Asset.STYLE);
        plugins.current(entry);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate())
                .header("X-Content-Type-Options","nosniff")
                .contentType(MediaType.parseMediaType(module ? "text/javascript" : "text/css")).body(bytes);
    }

    private static AccessDeniedException denied() { return new AccessDeniedException("Current plugin menu required"); }
}
