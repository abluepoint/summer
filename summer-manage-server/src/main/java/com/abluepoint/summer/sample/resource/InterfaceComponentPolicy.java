package com.abluepoint.summer.sample.resource;

import java.util.Set;

/** Exact component-owned applicant entries retain their scope, subject and state protocols. */
public final class InterfaceComponentPolicy {
  private InterfaceComponentPolicy() {}

  private static final String ROOT = "com.abluepoint.summer.sample.";
  // These installed component seams retain their own subject, attestation, scope and
  // state checks. Classification delegates to those checks; it grants no business permission.
  private static final Set<String> COMPONENT_ENTRIES = Set.of(
      "authorization.api.permission.PluginAssets#asset|GET:/api/v1/enterprises/{enterpriseId}/plugin-ui/{pluginId}/{installId}/{revision}/{pageId}/{asset}",
      "authorization.api.permission.PluginAssets#asset|GET:/api/v1/platform/plugin-ui/{pluginId}/{installId}/{revision}/{pageId}/{asset}",
      "identity.SessionController#session|GET:/api/v1/session",
      "identity.SessionController#logout|DELETE:/api/v1/session",
      "identity.PersonalAvatarController#avatar|GET:/api/v1/profile/avatar",
      "identity.PersonalAvatarController#upload|POST:/api/v1/profile/avatar",
      "identity.PersonalAvatarController#delete|DELETE:/api/v1/profile/avatar",
      "identity.PersonalFamilyController#list|GET:/api/v1/profile/families",
      "identity.PersonalFamilyController#create|POST:/api/v1/profile/families",
      "identity.PersonalFamilyController#respond|POST:/api/v1/profile/family-invitations/{invitationId}",
      "identity.PersonalProfileController#profile|GET:/api/v1/profile",
      "identity.PersonalProfileController#identityVerification|GET:/api/v1/profile/identity-verification",
      "identity.PersonalProfileController#submitIdentityVerification|POST:/api/v1/profile/identity-verification",
      "identity.PersonalProfileController#businessOptions|GET:/api/v1/profile/business-options",
      "identity.PersonalProfileController#areas|GET:/api/v1/profile/areas",
      "identity.PersonalProfileController#save|PUT:/api/v1/profile",
      "identity.PersonalProfileController#changePassword|POST:/api/v1/profile/password",
      "identity.PersonalProfileController#securityContacts|GET:/api/v1/profile/security-contacts",
      "identity.PersonalProfileController#saveSecurityPhone|PUT:/api/v1/profile/security-contacts/phone",
      "identity.PersonalProfileController#saveSecurityEmail|PUT:/api/v1/profile/security-contacts/email",
      "identity.PersonalProfileController#sendSecurityEmailCode|POST:/api/v1/profile/security-contacts/email/verification-code",
      "identity.PersonalProfileController#sessions|GET:/api/v1/profile/sessions",
      "identity.PersonalProfileController#revokeSession|DELETE:/api/v1/profile/sessions/{reference}",
      "identity.SystemMessagesController#events|GET:/api/v1/profile/messages/events",
      "identity.SystemMessagesController#list|GET:/api/v1/profile/messages",
      "identity.SystemMessagesController#delete|DELETE:/api/v1/profile/messages/{id}",
      "identity.SystemMessagesController#clearThrough|POST:/api/v1/profile/messages/{id}/clear-through",
      "identity.SystemMessagesController#clearReadThrough|POST:/api/v1/profile/messages/{id}/clear-read-through",
      "identity.SystemMessagesController#read|POST:/api/v1/profile/messages/{id}/read",
      "identity.SystemMessagesController#readThrough|POST:/api/v1/profile/messages/{id}/read-through",
      "identity.PersonalDevicesController#list|GET:/api/v1/profile/devices",
      "identity.PersonalDevicesController#register|POST:/api/v1/profile/devices",
      "identity.PersonalDevicesController#remove|DELETE:/api/v1/profile/devices/{fingerprint}",
      "identity.PersonalTwoStepVerificationController#state|GET:/api/v1/profile/two-step-verification",
      "identity.PersonalTwoStepVerificationController#sendEmail|POST:/api/v1/profile/two-step-verification/email/code",
      "identity.PersonalTwoStepVerificationController#saveEmail|PUT:/api/v1/profile/two-step-verification/email",
      "identity.PersonalTwoStepVerificationController#startSetup|POST:/api/v1/profile/two-step-verification/authenticator/setup",
      "identity.PersonalTwoStepVerificationController#saveAuthenticator|PUT:/api/v1/profile/two-step-verification/authenticator",
      "connection.ConnectionController#catalog|PUT:/internal/v1/connection-services/{serviceId}/connections/{connectionId}/catalog",
      "mcpauthorization.McpAuthorizationController#decide|POST:/internal/v1/mcp/execution-decisions",
      "mcpauthorization.McpAuthorizationController#claim|POST:/internal/v1/mcp/execution-permits/{id}:claim",
      "physicalconnection.PhysicalExecutionController#invoke|POST:/internal/v1/connections/{connectionId}/tools/{tool}:invoke",
      "auditledger.AuditLedgerController#append|POST:/internal/v1/audit-events",
      "auditledger.AuditLedgerController#complete|POST:/internal/v1/mcp/invocations/{invocationId}:complete",
      "auditledger.AuditLedgerController#reconcile|POST:/internal/v1/mcp/invocations/{invocationId}:reconcile",
      "authorization.policy.PolicyController#evaluate|POST:/internal/v1/authorization/evaluate",
      "operations.RuntimeDiagnosticsController#runtime|GET:/internal/v1/diagnostics/runtime",
      "operations.RedisDiagnosticsController#redis|GET:/internal/v1/diagnostics/redis");

  public static boolean componentOwned(String owner, String handler, String method, String template) {
    if (applicant(owner, method, template) || runtimeCheckIn(owner, handler, method, template)) return true;
    if (!owner.startsWith(ROOT)) return false;
    String verb = "HEAD".equals(method) ? "GET" : method;
    return COMPONENT_ENTRIES.contains(owner.substring(ROOT.length()) + "#" + handler + "|" + verb + ":" + template);
  }

  public static boolean runtimeCheckIn(String owner, String handler, String method, String template) {
    return "POST".equals(method) && (ROOT + "runtimeconnection.RuntimeCheckInController").equals(owner)
        && "checkIn".equals(handler)
        && "/api/v1/public/runtime-connections/{runtimeId}/check-in".equals(template)
        || "PUT".equals(method) && (ROOT + "runtimeconnection.RuntimeCheckInController").equals(owner)
        && "reportAppServer".equals(handler)
        && "/api/v1/public/runtime-connections/{runtimeId}/app-server-forward".equals(template)
        || ((ROOT + "runtimeconnection.RuntimeCodexController").equals(owner)
        && ("POST".equals(method) && "events".equals(handler)
            && "/api/v1/public/runtime-connections/{runtimeId}/codex/events".equals(template)
            || "GET".equals(method) && "commands".equals(handler)
            && "/api/v1/public/runtime-connections/{runtimeId}/codex/commands".equals(template)));
  }

  public static boolean applicant(String owner, String method, String template) {
    return owner.equals("com.abluepoint.summer.sample.invitation.InvitationController")
        && Set.of(
                "POST:/api/v1/enterprises/{enterpriseId}/join-applications",
                "PATCH:/api/v1/enterprises/{enterpriseId}/join-applications/{id}",
                "POST:/api/v1/enterprises/{enterpriseId}/join-applications/{id}:withdraw",
                "POST:/api/v1/invitations/{token}:accept",
                "POST:/api/v1/invitations/{token}:reject")
            .contains(method + ":" + template);
  }
}
