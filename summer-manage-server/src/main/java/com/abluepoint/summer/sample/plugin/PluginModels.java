package com.abluepoint.summer.sample.plugin;

import java.time.Instant;
import java.util.List;
import java.util.Map;

record PluginRegisterRequest(String pluginId, String version, String artifactDigest) {}
record PluginPreflightRequest(String version, String artifactDigest) {}
record PluginUpgradeRequest(String version, String artifactDigest, String planDigest) {}
record PluginPreflightView(String version, long revision, long bindingRevision, String mode,
                           List<String> tables, List<com.abluepoint.summer.plugin.spring.api.PluginSchema.Step> steps,
                           String problem, String planDigest) {}
record PluginView(String pluginId, String displayName, String version, String artifactDigest,
                  PluginStatus status, boolean trusted, String diagnostic, long revision,
                  List<String> capabilities, List<PluginMenu> menus,
                  List<PluginConfiguration> configuration, String apiBasePath,
                  List<String> dataResources, String source) {}
record ApprovedPluginRelease(String pluginId, String publisher, String version, String artifactDigest,
                             String change, String symbolicName, int bundleCount) {}
record PluginBundleView(String symbolicName, String version, String sharedFeature) {}
record PluginReleaseInfo(String publisher, String domain, String featureName, PluginBundleView mainBundle,
                         List<PluginBundleView> dependencies, String spiRange, String uiSdkRange,
                         int menuCount, int endpointCount, List<String> dataResources) {}
record PluginCatalogView(String runtimeStatus, int uploadMaxBytes, List<ApprovedPluginRelease> approved,
                         List<String> pendingCleanup, List<String> unavailable,
                         Map<String, PluginReleaseInfo> releases) {}
record PluginPage(List<PluginView> items, long revision,
                  @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                  PluginCatalogView catalog) {}
record PluginEndpointView(String method, String path) {}
record PluginPackageMenu(String menuId, String title, String clientCode) {}
record PluginTableView(String id, List<String> read, List<String> write,
                       com.abluepoint.summer.plugin.api.PluginDataResource.Scope scope) {}
record PluginDatabaseView(String mode, List<PluginTableView> resources) {}
record PluginConfigurationReadView(String operation, List<String> dictionaries, List<String> parameters) {}
record PluginPackageView(String pluginId, String displayName, String version, String domain,
                         String symbolicName, String bundleName, String vendor, String description,
                         String spiRange, String uiSdkRange, String sha256, String publisher,
                         String artifactDigest, String installedVersion, List<PluginPackageMenu> menus,
                         List<PluginEndpointView> endpoints, PluginDatabaseView database,
                         List<PluginConfigurationReadView> configurationReads) {}
record PluginJournalView(String status, Long committed, Long pending) {}
record PluginDiagnosticView(String pluginId, String version, boolean trusted, boolean compatible,
                            PluginStatus status, String diagnostic, List<String> problems,
                            long revision, String publisher, String domain, List<String> menus,
                            List<PluginEndpointView> endpoints, String installId, String registeredBy,
                            Instant createdAt, Instant updatedAt,
                            com.abluepoint.summer.plugin.api.PluginRuntime.BundleInfo bundle, PluginDatabaseView database,
                            List<PluginConfigurationReadView> configurationReads, PluginJournalView businessAudit) {}
record PluginHistoryItem(String pluginId, String action, String actor, Instant createdAt,
                         String version, PluginStatus status, long revision, String requestId,
                         String displayName, String artifactDigest) {}
record PluginHistoryPage(List<PluginHistoryItem> items, long total, Map<String, PluginReleaseInfo> releases) {}
enum PluginStatus { REGISTERED, ENABLED, DISABLED, INCOMPATIBLE, UNINSTALLED }

