package com.abluepoint.summer.sample.authorization.application.permission;

import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.authorization.UnifiedAuthorizationService;
import com.abluepoint.summer.sample.authorization.domain.permission.PermissionReturnCode;
import com.abluepoint.summer.sample.authorization.infrastructure.permission.ManagedInterfaceResources;
import com.abluepoint.summer.security.authorization.ResourceAuthorization;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Display qualification uses trusted installed operations and the same current resource decision.
 */
@Service
@org.springframework.modulith.NamedInterface("management")
public class InterfaceOperationService {
  private record Operation(String method, String path, boolean management, List<String> scopes) {}

  private static Operation management(String method, String suffix, String... scopes) {
    return new Operation(method, suffix, true, List.of(scopes));
  }

  private static final Map<String, Operation> OPERATIONS =
      Map.ofEntries(
          Map.entry("plugins.sources.list", management("GET", "/plugins/data-sources", "platform.plugins.read")),
          Map.entry("plugins.sources.check", management("POST", "/plugins/data-sources:check", "platform.plugins.write")),
          Map.entry("plugins.sources.save", management("PUT", "/plugins/data-sources", "platform.plugins.write")),
          Map.entry("plugins.sources.remove", management("DELETE", "/plugins/data-sources", "platform.plugins.write")),
          Map.entry("plugins.register", management("POST", "/plugins", "platform.plugins.write")),
          Map.entry("plugins.inspect", management("POST", "/plugins/package", "platform.plugins.write")),
          Map.entry("plugins.enable", management("POST", "/plugins/{pluginId}:enable", "platform.plugins.write")),
          Map.entry("plugins.disable", management("POST", "/plugins/{pluginId}:disable", "platform.plugins.write")),
          Map.entry("plugins.retryAudit", management("POST", "/plugins/{pluginId}:retry-audit", "platform.plugins.write")),
          Map.entry("plugins.uninstall", management("POST", "/plugins/{pluginId}:uninstall", "platform.plugins.write")),
          Map.entry("plugins.diagnostic", management("GET", "/plugins/{pluginId}/diagnostic", "platform.plugins.read")),
          Map.entry("plugins.history", management("GET", "/plugins/operations", "platform.plugins.read")),
          Map.entry("interfaceResources.logAction", management("PUT", "/api/v1/platform/interface-resources/log-action",
              "platform.capabilities.write")),
          Map.entry("systemMessages.delete", management("DELETE", "/system-messages/{id}")),
          Map.entry("systemMessages.deleteAll", management("DELETE", "/system-messages")),
          Map.entry("divisions.create", new Operation("POST", "/api/v1/platform/administrative-divisions",
              false, List.of("platform.dictionary.create", "platform.dictionary.write"))),
          Map.entry("divisions.update", new Operation("PUT", "/api/v1/platform/administrative-divisions/{id}",
              false, List.of("platform.dictionary.update", "platform.dictionary.write"))),
          Map.entry("divisions.delete", new Operation("DELETE", "/api/v1/platform/administrative-divisions/{id}",
              false, List.of("platform.dictionary.write"))),
          Map.entry("menu.layout.write", management("PATCH", "/authorization/menu-layout")),
          Map.entry(
              "menu.manifest.write",
              management("PUT", "/api/v1/platform/authorization/menu-manifest")),
          Map.entry("groups.create", management("POST", "/permission-groups")),
          Map.entry("groups.update", management("PATCH", "/permission-groups/{id}")),
          Map.entry("groups.delete", management("DELETE", "/permission-groups/{id}")),
          Map.entry("permissions.create", management("POST", "/permissions")),
          Map.entry("permissions.update", management("PATCH", "/permissions/{id}")),
          Map.entry("permissions.delete", management("DELETE", "/permissions/{id}")),
          Map.entry("permissions.interfaces.write", management("PUT", "/permissions/{permissionId}/interfaces")),
          Map.entry("permissions.menus.write", management("PUT", "/permissions/{permissionId}/menus")),
          Map.entry("familyRoles.create", management("POST", "/family/roles")),
          Map.entry("familyRoles.delete", management("DELETE", "/family/roles/{id}")),
          Map.entry("familyRoles.update", management("PATCH", "/family/roles/{id}")),
          Map.entry("familyRoles.permissions.write", management("PUT", "/family/roles/{id}/permissions")),
          Map.entry("familyGroups.create", management("POST", "/family-user-groups")),
          Map.entry("familyGroups.edit", management("PUT", "/family-user-groups/{id}")),
          Map.entry("familyGroups.delete", management("DELETE", "/family-user-groups/{id}")),
          Map.entry("platformFamilies.create", management("POST", "/family-information")),
          Map.entry("platformFamilies.update", management("PUT", "/family-information/{tenantId}")),
          Map.entry("platformFamilies.owner", management("PUT", "/family-information/{tenantId}/owner")),
          Map.entry("personalRoles.create", management("POST", "/personal/roles")),
          Map.entry("personalRoles.delete", management("DELETE", "/personal/roles/{id}")),
          Map.entry("personalRoles.update", management("PATCH", "/personal/roles/{id}")),
          Map.entry("personalRoles.permissions.write", management("PUT", "/personal/roles/{id}/permissions")),
          Map.entry("roles.create", management("POST", "/roles")),
          Map.entry("roles.delete", management("DELETE", "/roles/{id}")),
          Map.entry("roles.update", management("PATCH", "/roles/{id}")),
          Map.entry("roles.permissions.write", management("PUT", "/roles/{id}/permissions")),
          Map.entry("personalGroups.create", management("POST", "/personal-user-groups")),
          Map.entry("personalGroups.edit", management("PUT", "/personal-user-groups/{id}")),
          Map.entry("personalGroups.delete", management("DELETE", "/personal-user-groups/{id}")),
          Map.entry("enterpriseGroups.roles", management("PUT", "/user-groups/{id}/roles")),
          Map.entry("roster.groups", management("PUT", "/user-roster/user-groups/{id}")),
          Map.entry("roster.groupRead", management("GET", "/members/{memberId}/user-groups")),
          Map.entry("roster.add", management("POST", "/user-roster", "enterprise.members.write")),
          Map.entry("roster.remove", management("DELETE", "/user-roster/{username}", "enterprise.members.write")),
          Map.entry("departments.create", management("POST", "/departments", "enterprise.organization.write", "enterprise.organizations.write")),
          Map.entry("departments.edit", management("PUT", "/departments/{id}", "enterprise.organization.write", "enterprise.organizations.write")),
          Map.entry("departments.delete", management("DELETE", "/departments/{id}", "enterprise.organization.write", "enterprise.organizations.write")),
          Map.entry("departments.staff", management("PUT", "/departments/{id}/members/{username}", "enterprise.organization.write", "enterprise.organizations.write")),
          Map.entry("enterpriseGroups.assign", management("PUT", "/members/{memberId}/user-groups")),
          Map.entry("userGroups.create", management("POST", "/user-groups")),
          Map.entry("userGroups.edit", management("PUT", "/user-groups/{id}")),
          Map.entry("userGroups.delete", management("DELETE", "/user-groups/{id}")),
          Map.entry("files.repositories", management("GET", "/files")),
          Map.entry("fileStoragePolicies.folders", management("GET", "/file-storage-policies/repositories/{id}/folders")),
          Map.entry("files.upload", management("POST", "/files/{id}/upload")),
          Map.entry("files.folder", management("POST", "/files/{id}/folders")),
          Map.entry("files.delete", management("DELETE", "/files/{id}/entries")),
          Map.entry("files.download", management("GET", "/files/{id}/download")),
          Map.entry("applications.create", management("POST", "/api/security/applications", "security.oauth-client.write")),
          Map.entry("applications.edit", management("PATCH", "/api/security/applications/{applicationId}", "security.oauth-client.write")),
          Map.entry("applications.status", management("PATCH", "/api/security/oauth-clients/{clientId}", "security.oauth-client.write")),
          Map.entry("applications.delete", management("DELETE", "/api/security/applications/{applicationId}", "security.oauth-client.write")),
          Map.entry("applications.credentials", management("POST", "/api/security/applications/{applicationId}/credentials", "security.oauth-client.write")),
          Map.entry("applications.rotate", management("POST", "/api/security/applications/{applicationId}/credentials/rotate", "security.oauth-client.write")),
          Map.entry("applications.security.read", management("GET", "/api/security/applications/{applicationId}/security", "security.oauth-client.read")),
          Map.entry("applications.security.write", management("PUT", "/api/security/applications/{applicationId}/security", "security.oauth-client.write")),
          Map.entry("applications.permissions.read", management("GET", "/api/security/applications/{applicationId}/permissions", "security.oauth-client.read")),
          Map.entry("applications.permissions.write", management("PUT", "/api/security/applications/{applicationId}/permissions", "security.oauth-client.write")),
          Map.entry("runtimeConnections.create", new Operation("POST", "/api/v1/enterprises/{enterpriseId}/runtime-connections",
              false, List.of("enterprise.agent-runtimes.write"))),
          Map.entry("runtimeConnections.status", new Operation("PATCH", "/api/v1/enterprises/{enterpriseId}/runtime-connections/{runtimeId}",
              false, List.of("enterprise.agent-runtimes.write"))),
          Map.entry("runtimeConnections.access", new Operation("GET", "/api/v1/enterprises/{enterpriseId}/runtime-connections/{runtimeId}/access",
              false, List.of("enterprise.agent-runtimes.write"))),
          Map.entry("runtimeConnections.authorize", new Operation("PUT", "/api/v1/enterprises/{enterpriseId}/runtime-connections/{runtimeId}/access",
              false, List.of("enterprise.agent-runtimes.write"))),
          Map.entry("runtimeConnections.delete", new Operation("DELETE", "/api/v1/enterprises/{enterpriseId}/runtime-connections/{runtimeId}",
              false, List.of("enterprise.agent-runtimes.write"))),
          Map.entry("runtimeConnections.rotate", new Operation("POST", "/api/v1/enterprises/{enterpriseId}/runtime-connections/{runtimeId}:rotate",
              false, List.of("enterprise.agent-runtimes.write"))),
          Map.entry("tenantInformation.edit", management("PUT", "/information")),
          Map.entry("enterpriseInfo.create", management("POST", "/enterprise-information")),
          Map.entry("enterpriseInfo.disable", management("POST", "/enterprise-information/{id}/disable")),
          Map.entry("enterpriseInfo.delete", management("DELETE", "/enterprise-information/{id}")),
          Map.entry("enterpriseInfo.edit", management("PUT", "/enterprise-information/{id}")),
          Map.entry("fileRepositories.create", management("POST", "/file-repositories")),
          Map.entry("fileRepositories.credentials", management("PUT", "/file-repositories/{id}/credentials")),
          Map.entry("fileRepositories.remove", management("DELETE", "/file-repositories/{id}")),
          Map.entry("projectFileGrants.list", management("GET", "/file-repositories/{id}/project-files")),
          Map.entry("projectFileGrants.options", management("GET", "/file-repositories/{id}/project-files/options")),
          Map.entry("projectFileGrants.save", management("PUT", "/file-repositories/{id}/project-files")),
          Map.entry("mailAccounts.create", management("POST", "/mail-accounts")),
          Map.entry("mailAccounts.edit", management("PUT", "/mail-accounts/{id}")),
          Map.entry("mailAccounts.delete", management("DELETE", "/mail-accounts/{id}")),
          Map.entry("mailAccounts.password", management("PUT", "/mail-accounts/{id}/password")),
          Map.entry("mailAccounts.sendTest", management("POST", "/mail-accounts/{id}/send-test")),
          Map.entry("mailAccounts.senderSettings", management("PUT", "/mail-accounts/sender-settings")),
          Map.entry("mailTemplates.create", management("POST", "/mail-templates")),
          Map.entry("mailTemplates.edit", management("PUT", "/mail-templates/{id}")),
          Map.entry("mailTemplates.delete", management("DELETE", "/mail-templates/{id}")),
          Map.entry("fileStoragePolicies.saveAvatar", management("PUT", "/file-storage-policies/avatar")),
          Map.entry("fileStoragePolicies.saveIdentityDocument", management("PUT", "/file-storage-policies/identity-document")),
          Map.entry("fileStoragePolicies.saveApplicationIcon", management("PUT", "/file-storage-policies/application-icon")),
          Map.entry("fileStoragePolicies.saveMailTemplateImages", management("PUT", "/file-storage-policies/mail-template-images")),
          Map.entry("fileStoragePolicies.saveSystemLogo", management("PUT", "/file-storage-policies/system-logo")),
          Map.entry("fileStoragePolicies.savePluginAttachments", management("PUT", "/file-storage-policies/plugin-attachments")),
          Map.entry("fileStoragePolicies.removePluginAttachments", management("DELETE", "/file-storage-policies/plugin-attachments")),
          Map.entry("systemSettings.save", management("PUT", "/system-settings")),
          Map.entry("platformDirectory.assignGroup", management("PUT", "/administrators/user-groups/{id}")),
          Map.entry("platformDirectory.add", management("POST", "/administrators")),
          Map.entry("platformDirectory.remove", management("DELETE", "/administrators/{username}")),
          Map.entry("platformDirectory.create", management("POST", "/platform-departments")),
          Map.entry("platformDirectory.edit", management("PUT", "/platform-departments/{id}")),
          Map.entry("platformDirectory.delete", management("DELETE", "/platform-departments/{id}")),
          Map.entry("platformDirectory.staff", management("PUT", "/platform-departments/{id}/members/{username}")),
          Map.entry("roles.assign", management("PUT", "/users/{username}/roles")),
          Map.entry(
              "organization.create",
              management(
                  "POST",
                  "/org-units",
                  "enterprise.organization.write",
                  "enterprise.organizations.write")),
          Map.entry(
              "organization.update",
              management(
                  "PATCH",
                  "/org-units/{unitId}",
                  "enterprise.organization.write",
                  "enterprise.organizations.write")),
          Map.entry(
              "organization.delete",
              management(
                  "DELETE",
                  "/org-units/{unitId}",
                  "enterprise.organization.write",
                  "enterprise.organizations.write")),
          Map.entry(
              "organization.assign",
              management(
                  "PUT",
                  "/org-assignments:batch",
                  "enterprise.organization.write",
                  "enterprise.organizations.write")),
          Map.entry("members.read", management("GET", "/members", "enterprise.members.read")),
          Map.entry("members.create", management("POST", "/members", "enterprise.members.write")),
          Map.entry(
              "members.disable",
              management("POST", "/members/{memberId}:disable", "enterprise.members.write")),
          Map.entry(
              "members.enable",
              management("POST", "/members/{memberId}:enable", "enterprise.members.write")),
          Map.entry(
              "members.leave",
              management("POST", "/members/{memberId}:leave", "enterprise.members.write")),
          Map.entry(
              "identity.users.create",
              management("POST", "/api/users", "enterprise.members.write")),
          Map.entry(
              "identity.users.write",
              management("PATCH", "/api/users/{username}", "enterprise.members.write")),
          Map.entry("identity.platform.profile", management("GET", "/api/v1/platform/users/{username}/profile")),
          Map.entry("identity.platform.saveProfile", management("PUT", "/api/v1/platform/users/{username}/profile")),
          Map.entry("identity.platform.contacts", management("GET", "/api/v1/platform/users/{username}/contacts")),
          Map.entry("identity.platform.saveContacts", management("PUT", "/api/v1/platform/users/{username}/contacts")),
          Map.entry("identity.platform.resetPassword", management("POST", "/api/v1/platform/users/{username}/password")),
          Map.entry("identity.platform.sessions", management("GET", "/api/v1/platform/users/{username}/sessions")),
          Map.entry("identity.platform.revokeSession", management("DELETE", "/api/v1/platform/users/{username}/sessions/{reference}")),
          Map.entry("identity.platform.identityQueue", management("GET", "/api/v1/platform/users/identity-verification")),
          Map.entry("identity.platform.identityDocument", management("GET",
              "/api/v1/platform/users/{username}/identity-verification/{revision}/documents/{side}",
              "platform.capabilities.read")),
          Map.entry("identity.platform.approveIdentity", management("POST", "/api/v1/platform/users/{username}/identity-verification/approve")),
          Map.entry("identity.platform.rejectIdentity", management("POST", "/api/v1/platform/users/{username}/identity-verification/reject")),
          Map.entry(
              "customer.read",
              new Operation("GET", "/api/customers", false, List.of("customer.read"))),
          Map.entry(
              "customer.create",
              new Operation("POST", "/api/customers", false, List.of("customer.write"))),
          Map.entry(
              "customer.update",
              new Operation(
                  "PATCH", "/api/customers/{username}", false, List.of("customer.write"))),
          Map.entry(
              "customer.delete",
              new Operation(
                  "DELETE", "/api/customers/{username}", false, List.of("customer.write"))));
  private final ManagedPermissionAccess access;
  private final UnifiedAuthorizationService authorization;
  private final ManagedInterfaceResources resources;
  private final ObjectProvider<RequestMappingHandlerMapping> mappings;
  private final ObjectProvider<com.abluepoint.summer.sample.authorization.AuthorizationService> legacy;
  private static final Set<String> BUSINESS_ACTIONS = BusinessOperationQualifications.ACTIONS;
  private final ObjectProvider<com.abluepoint.summer.sample.resource.BusinessOperationHints> businessHints;

  public InterfaceOperationService(
      ManagedPermissionAccess access,
      UnifiedAuthorizationService authorization,
      ManagedInterfaceResources resources,
      ObjectProvider<RequestMappingHandlerMapping> mappings,
      ObjectProvider<com.abluepoint.summer.sample.authorization.AuthorizationService> legacy,
      ObjectProvider<com.abluepoint.summer.sample.resource.BusinessOperationHints> businessHints) {
    this.access = access;
    this.authorization = authorization;
    this.resources = resources;
    this.mappings = mappings;
    this.legacy = legacy;
    this.businessHints = businessHints;
  }

  public Map<String, Boolean> qualify(
      Domain domain, Authentication actor, List<String> actions, String requestId) {
    if (actions == null
        || actions.isEmpty()
        || actions.size() > 100
        || actions.stream().anyMatch(x -> !OPERATIONS.containsKey(x) && !BUSINESS_ACTIONS.contains(x)))
      throw SummerException.withMessage(
          PermissionReturnCode.INVALID, "Known operation actions required");
    Map<String, Boolean> result = new LinkedHashMap<>();
    boolean managed = access.managed(domain);
    for (String key : actions) {
      if (!Domain.platform().equals(domain)
          && (key.startsWith("divisions.") || key.startsWith("permissions.") || key.startsWith("groups.")
              || key.startsWith("menu.") || key.startsWith("tasks.") || key.startsWith("plugins."))) {
        result.put(key, false);
        continue;
      }
      if (!managed) {
        result.put(key, legacyAllowed(domain, actor, key, requestId));
        continue;
      }
      if (BUSINESS_ACTIONS.contains(key)) {
        var providers = businessHints.orderedStream().filter(h -> h.supports(key)).toList();
        result.put(key, access.active(domain, actor) && providers.size() == 1
            && providers.getFirst().allowed(domain, actor, key));
        continue;
      }
      var operation = OPERATIONS.get(key);
      boolean allowed = false;
      String path =
          operation.path().startsWith("/api/")
              ? operation.path()
              : (domain.kind().equals("PLATFORM")
                      ? "/api/v1/platform"
                      : "/api/v1/enterprises/{enterpriseId}")
                  + operation.path();
      boolean write = !Set.of("GET", "HEAD", "OPTIONS").contains(operation.method());
      boolean delegated =
          operation.scopes().isEmpty()
              ? access.delegated(domain, actor, write)
              : ManagedConsumerAccess.delegated(actor, operation.scopes().toArray(String[]::new));
      if (access.active(domain, actor) && delegated) {
        var candidates =
            mappings
                .orderedStream()
                .flatMap(m -> m.getHandlerMethods().entrySet().stream())
                .filter(
                    e ->
                        e.getKey().getPatternValues().contains(path)
                            && e.getKey().getMethodsCondition().getMethods().stream()
                                .anyMatch(v -> v.name().equals(operation.method())))
                .toList();
        if (candidates.size() == 1 && candidates.getFirst().getKey().getCustomCondition() == null) {
          var entry = candidates.getFirst();
          var mapping =
              ManagedInterfaceResources.mvc(
                  operation.method(), path, entry.getValue(), entry.getKey());
          if (!mapping.configurable() || !mapping.domainKind().equals(domain.kind())) {
            result.put(key, false);
            continue;
          }
          var resource = resources.registered(mapping);
          allowed =
              authorization
                      .decide(new ResourceAuthorization.Request(domain, actor, resource, requestId))
                      .allowed()
                  && (!operation.management() || access.roleAllows(domain, actor, resource.id()));
        }
      }
      result.put(key, allowed);
    }
    return result;
  }

  /** Target operation hints never revive the old business engine. */
  private boolean legacyAllowed(Domain domain, Authentication actor, String action, String requestId) {
    if (action.startsWith("divisions.") && Domain.platform().equals(domain)) {
      return ManagedConsumerAccess.delegated(actor, OPERATIONS.get(action).scopes().toArray(String[]::new));
    }
    return false;
  }
}
