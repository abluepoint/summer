package com.abluepoint.summer.sample.authorization;

import com.abluepoint.summer.mvc.annotation.Field;

import com.abluepoint.summer.common.error.SummerException;

import com.abluepoint.summer.common.response.ApiResponse;
import com.abluepoint.summer.mvc.request.RequestIdAccessor;
import com.abluepoint.summer.mvc.validate.FieldValues;
import com.abluepoint.summer.mvc.validate.FieldValidationException;
import com.abluepoint.summer.security.audit.SecurityAuditLogger;
import com.abluepoint.summer.security.autoconfigure.storage.SummerConsentStore;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsent;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.multipart.MultipartFile;

import java.net.URI;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@ConditionalOnBean({JdbcSummerOAuthClientStore.class, SummerConsentStore.class})
@ConditionalOnProperty(prefix = "summer.security.storage", name = "consent", havingValue = "jdbc")
class OAuthClientManagementController implements FieldValidationException.Mapper {
    public static final String APPLICATIONS_PATH = "/api/security/applications";
    private final JdbcSummerOAuthClientStore clients;
    private final SummerConsentStore consents;
    private final RequestIdAccessor requestId;
    private final SecurityAuditLogger audit;
    private final PasswordEncoder passwords;
    private final SecureRandom random = new SecureRandom();

    OAuthClientManagementController(JdbcSummerOAuthClientStore clients,
                                    SummerConsentStore consents,
                                    RequestIdAccessor requestId,
                                    SecurityAuditLogger audit, PasswordEncoder passwords) {
        this.clients = clients;
        this.consents = consents;
        this.requestId = requestId;
        this.audit = audit;
        this.passwords = passwords;
    }

    @GetMapping("/api/security/oauth-clients")
    @PreAuthorize("hasAuthority('SCOPE_security.oauth-client.read')")
    ResponseEntity<ApiResponse<Map<String, Object>>> listClients(Authentication authentication) {
        List<Map<String, Object>> items = clients.managementProjection();
        audit.record("oauth_client_metadata_read", authentication.getName(), Map.of("count", items.size(), "requestId", requestId.currentRequestId()));
        return ok(Map.of("items", items, "applications", clients.applications()));
    }

    @Field(param = "tenantId", style = "requestTextStyle", required = false)
    @Field(param = "enterpriseId", style = "requestTextStyle", required = false)
    @Field(param = "name", style = "applicationNameStyle")
    @Field(param = "description", style = "applicationDescriptionStyle")
    @Field(param = "serviceUrl", style = "applicationServiceUrlStyle", required = false)
    @Field(param = "servicePath", style = "applicationServicePathStyle", required = false)
    @Field(param = "accessType", style = "applicationAccessTypeStyle", required = false)
    @Field(param = "redirectUris", style = "applicationRedirectUrisStyle", required = false)
    @Field(param = "owner", style = "requestTextStyle", required = false)
    @PostMapping(value = APPLICATIONS_PATH, consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('SCOPE_security.oauth-client.write')")
    ResponseEntity<ApiResponse<Map<String, Object>>> createApplication(@RequestParam(required = false) String enterpriseId,
                @RequestParam String name, @RequestParam String description, @RequestParam(required = false) String owner,
                @RequestPart(required = false) MultipartFile icon, Authentication authentication) {
        try {
            // Older forms may still send enterpriseId and owner. Use the authenticated context instead.
            String tenant = EnterpriseRequestContext.resolve(authentication);
            var fields = profileFields();
            String accessType = fields.get("accessType", String.class);
            String rawRedirects = fields.get("redirectUris", String.class);
            String serviceUrl = fields.get("serviceUrl", String.class);
            String servicePath = fields.get("servicePath", String.class);
            boolean login = ApplicationConnectionAccess.LOGIN.equals(accessType);
            if (login && blank(rawRedirects)) throw new IllegalArgumentException("Redirect URIs are required for public login");
            if (!login && !blank(rawRedirects)) throw new IllegalArgumentException("Only public login accepts redirect URIs");
            if (ApplicationConnectionAccess.PROXY.equals(accessType)) {
                if (servicePath == null) throw new IllegalArgumentException("An application service path is required");
                String id = clients.createApplication(tenant, name.trim(), clientName(authentication.getName()), description.trim(),
                        serviceUrl, ApplicationIcon.thumbnail(icon), null, null, null, servicePath);
                audit.record("application_profile_created", authentication.getName(), Map.of("applicationId", id, "requestId", requestId.currentRequestId()));
                return clientResponse(HttpStatus.CREATED, Map.of("applicationId", id, "version", 1), null);
            }
            if (servicePath != null) throw new IllegalArgumentException("Only login proxy applications accept a service path");
            String secret = newSecret();
            var builder = clientRegistration("app-" + UUID.randomUUID(), ApplicationConnectionAccess.MANAGED,
                    login ? redirectUris(ApplicationSecuritySettings.entries(rawRedirects)) : List.of(),
                    login ? List.of(ApplicationConnectionAccess.SERVICE_SCOPE, "openid", "profile")
                            : List.of(ApplicationConnectionAccess.SERVICE_SCOPE), passwords.encode(secret));
            if (login) builder.clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
                    .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE);
            RegisteredClient client = builder.clientName(clientName(name)).build();
            String id = clients.createApplication(tenant, name.trim(), clientName(authentication.getName()), description.trim(),
                    serviceUrl, ApplicationIcon.thumbnail(icon), client,
                    login ? ApplicationConnectionAccess.LOGIN : ApplicationConnectionAccess.SERVICE, secret, null);
            audit.record("application_profile_created", authentication.getName(), Map.of("applicationId", id, "requestId", requestId.currentRequestId()));
            return clientResponse(HttpStatus.CREATED, Map.of("applicationId", id, "version", 1, "clientId", client.getClientId()), secret);
        } catch (IllegalArgumentException failure) {
            throw SummerException.withMessage(OAuthManagementReturnCode.CLIENT_INVALID, failure.getMessage(), failure);
        }
    }

    @Field(param = "applicationId", style = "applicationIdStyle")
    @PostMapping(APPLICATIONS_PATH + "/{applicationId}/credentials")
    @PreAuthorize("hasAuthority('SCOPE_security.oauth-client.write')")
    ResponseEntity<ApiResponse<Map<String, Object>>> applicationCredentials(@PathVariable String applicationId,
                                                                             Authentication authentication) {
        var credentials = clients.credentials(applicationId);
        audit.record("application_credentials_read", authentication.getName(),
                Map.of("applicationId", applicationId, "requestId", requestId.currentRequestId()));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("X-Request-Id", requestId.currentRequestId())
                .body(ApiResponse.success(credentials, requestId.currentRequestId()));
    }

    @Field(param = "applicationId", style = "applicationIdStyle")
    @Field(param = "version", style = "requestLongParameterStyle")
    @PostMapping(APPLICATIONS_PATH + "/{applicationId}/credentials/rotate")
    @PreAuthorize("hasAuthority('SCOPE_security.oauth-client.write')")
    ResponseEntity<ApiResponse<Map<String, Object>>> rotateApplicationCredentials(@PathVariable String applicationId,
                  @RequestParam long version, Authentication authentication) {
        String secret = newSecret();
        String encodedSecret = passwords.encode(secret);
        String clientId = clients.rotateApplicationSecret(applicationId, version,
                clientRegistration("app-" + UUID.randomUUID(), ApplicationConnectionAccess.MANAGED, List.of(),
                        List.of(ApplicationConnectionAccess.SERVICE_SCOPE), encodedSecret), secret, encodedSecret);
        audit.record("oauth_client_credential_rotated", authentication.getName(),
                Map.of("applicationId", applicationId, "clientId", clientId, "requestId", requestId.currentRequestId()));
        return clientResponse(HttpStatus.OK, Map.of("clientId", clientId, "version", version + 1), secret);
    }

    @Field(param = "applicationId", style = "applicationIdStyle")
    @GetMapping(APPLICATIONS_PATH + "/{applicationId}/security")
    @PreAuthorize("hasAuthority('SCOPE_security.oauth-client.read')")
    ResponseEntity<ApiResponse<Map<String, Object>>> readSecuritySettings(@PathVariable String applicationId) {
        return ok(clients.securitySettings(applicationId));
    }

    @Field(param = "applicationId", style = "applicationIdStyle")
    @Field(param = "version", style = "requestLongStyle")
    @Field(param = "ipAllowlist", style = "applicationSecurityListStyle")
    @Field(param = "redirectUris", style = "applicationRedirectUrisStyle")
    @Field(param = "inAppLoginUrls", style = "applicationSecurityListStyle")
    @PutMapping(APPLICATIONS_PATH + "/{applicationId}/security")
    @PreAuthorize("hasAuthority('SCOPE_security.oauth-client.write')")
    ResponseEntity<ApiResponse<Map<String, Object>>> saveSecuritySettings(@PathVariable String applicationId,
            @RequestBody SecurityRequest body, Authentication authentication) {
        try {
            var callbacks = ApplicationSecuritySettings.entries(body.redirectUris());
            clients.updateSecuritySettings(applicationId, body.version(), new ApplicationSecuritySettings(
                    ApplicationSecuritySettings.validateIps(body.ipAllowlist()),
                    callbacks.isEmpty() ? callbacks : redirectUris(callbacks),
                    ApplicationSecuritySettings.validateInAppUrls(body.inAppLoginUrls())));
            audit.record("application_security_updated", authentication.getName(),
                    Map.of("applicationId", applicationId, "requestId", requestId.currentRequestId()));
            return ok(Map.of("version", body.version() + 1));
        } catch (IllegalArgumentException invalid) {
            throw SummerException.withMessage(OAuthManagementReturnCode.CLIENT_INVALID, invalid.getMessage(), invalid);
        }
    }

    @Field(param = "applicationId", style = "applicationIdStyle")
    @GetMapping(APPLICATIONS_PATH + "/{applicationId}/permissions")
    @PreAuthorize("hasAuthority('SCOPE_security.oauth-client.read')")
    ResponseEntity<ApiResponse<Map<String, Object>>> readApplicationPermissions(@PathVariable String applicationId) {
        return ok(clients.applicationPermissions(applicationId));
    }

    @Field(param = "applicationId", style = "applicationIdStyle")
    @Field(param = "version", style = "requestLongStyle")
    @Field(param = "permissionIds", style = "applicationSecurityListStyle")
    @PutMapping(APPLICATIONS_PATH + "/{applicationId}/permissions")
    @PreAuthorize("hasAuthority('SCOPE_security.oauth-client.write')")
    ResponseEntity<ApiResponse<Map<String, Object>>> saveApplicationPermissions(@PathVariable String applicationId,
            @RequestBody PermissionsRequest body, Authentication authentication) {
        try {
            clients.updateApplicationPermissions(applicationId, body.version(), ApplicationSecuritySettings.entries(body.permissionIds()));
            audit.record("application_permissions_updated", authentication.getName(),
                    Map.of("applicationId", applicationId, "requestId", requestId.currentRequestId()));
            return ok(Map.of("version", body.version() + 1));
        } catch (IllegalArgumentException invalid) {
            throw SummerException.withMessage(OAuthManagementReturnCode.CLIENT_INVALID, invalid.getMessage(), invalid);
        }
    }

    @Field(param = "applicationId", style = "requestTextStyle")
    @Field(param = "version", style = "requestLongParameterStyle")
    @Field(param = "name", style = "applicationNameStyle")
    @Field(param = "description", style = "applicationDescriptionStyle")
    @Field(param = "serviceUrl", style = "applicationServiceUrlStyle", required = false)
    @Field(param = "servicePath", style = "applicationServicePathStyle", required = false)
    @Field(param = "owner", style = "requestTextStyle", required = false)
    @Field(param = "removeIcon", style = "booleanStyle", required = false)
    @PatchMapping(value = APPLICATIONS_PATH + "/{applicationId}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('SCOPE_security.oauth-client.write')")
    ResponseEntity<ApiResponse<Map<String, Object>>> updateApplication(@PathVariable String applicationId,
                @RequestParam long version, @RequestParam String name, @RequestParam String description,
                @RequestParam(required = false) String owner, @RequestParam(defaultValue = "false") boolean removeIcon,
                @RequestPart(required = false) MultipartFile icon, Authentication authentication) {
        try {
            String id = applicationId(applicationId);
            if (version < 1 || (removeIcon && icon != null)) throw new IllegalArgumentException("Invalid application version or icon change");
            var fields = profileFields();
            long updated = clients.updateApplication(id, version, name.trim(), description.trim(),
                    fields.get("serviceUrl", String.class), fields.get("servicePath", String.class),
                    ApplicationIcon.thumbnail(icon), removeIcon);
            audit.record("application_profile_updated", authentication.getName(), Map.of("applicationId", id, "requestId", requestId.currentRequestId()));
            return ok(Map.of("applicationId", id, "version", updated));
        } catch (IllegalArgumentException failure) {
            throw SummerException.withMessage(OAuthManagementReturnCode.CLIENT_INVALID, failure.getMessage(), failure);
        }
    }

    private static FieldValues profileFields() {
        // Keep the registered handler signatures stable for existing interface resource grants.
        var context = (ServletRequestAttributes) RequestContextHolder.currentRequestAttributes();
        return FieldValues.from(context.getRequest());
    }

    @Field(param = "applicationId", style = "requestTextStyle")
    @Field(param = "version", style = "requestLongParameterStyle")
    @DeleteMapping(APPLICATIONS_PATH + "/{applicationId}")
    @PreAuthorize("hasAuthority('SCOPE_security.oauth-client.write')")
    ResponseEntity<ApiResponse<Map<String, Object>>> deleteApplication(@PathVariable String applicationId,
                @RequestParam long version, Authentication authentication) {
        try {
            String id = applicationId(applicationId);
            if (version < 1) throw new IllegalArgumentException("Invalid application version");
            clients.deleteApplication(id, version);
            audit.record("application_profile_deleted", authentication.getName(),
                    Map.of("applicationId", id, "requestId", requestId.currentRequestId()));
            return ok(Map.of("applicationId", id));
        } catch (IllegalArgumentException failure) {
            throw SummerException.withMessage(OAuthManagementReturnCode.CLIENT_INVALID, failure.getMessage(), failure);
        }
    }

    @Field(param = "enterpriseId", style = "requestTextStyle")
    @GetMapping(ApplicationConnectionAccess.SERVICE_PATH)
    ResponseEntity<ApiResponse<Map<String, Object>>> applicationProfile(@PathVariable String enterpriseId,
                                                                        Authentication authentication) {
        String registeredClientId = ApplicationConnectionAccess.serviceClient(authentication);
        if (registeredClientId == null || authentication.getAuthorities().stream().noneMatch(
                authority -> authority.getAuthority().equals("SCOPE_" + ApplicationConnectionAccess.SERVICE_SCOPE))) {
            throw new AccessDeniedException("The application profile read scope is required");
        }
        HttpServletRequest request = ((ServletRequestAttributes) RequestContextHolder.currentRequestAttributes()).getRequest();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header("X-Request-Id", requestId.currentRequestId())
                .body(ApiResponse.success(clients.applicationProfile(registeredClientId, enterpriseId, request.getRemoteAddr()), requestId.currentRequestId()));
    }

    @Field(param = "clientId", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "clientName", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "publicClient", required = false, nullable = true, style = "booleanStyle")
    @Field(param = "redirectUris", required = false, nullable = true, style = "requestStringsStyle")
    @Field(param = "scopes", required = false, nullable = true, style = "requestStringsStyle")
    @Field(param = "accessType", required = false, nullable = true, style = "applicationAccessTypeStyle")
    @Field(param = "tenantId", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "enterpriseId", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "owner", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "applicationId", required = false, nullable = true, style = "requestTextStyle")
    @PostMapping("/api/security/oauth-clients")
    @PreAuthorize("hasAuthority('SCOPE_security.oauth-client.write')")
    ResponseEntity<ApiResponse<Map<String, Object>>> create(@RequestBody ClientRequest body, Authentication authentication) {
        try {
            if (body == null || blank(body.clientId()) || body.scopes() == null || body.scopes().isEmpty())
                throw new IllegalArgumentException("clientId, clientName, redirectUris and scopes are required");
            String applicationId = body.applicationId() == null ? null : applicationId(body.applicationId());
            if (applicationId == null && blank(body.clientName())) throw new IllegalArgumentException("clientName is required");
            if (applicationId != null && (body.clientName() != null || body.selectedTenant() != null || body.owner() != null))
                throw new IllegalArgumentException("Update application details separately");
            String type = body.accessType();
            boolean legacy = applicationId == null && type == null && body.selectedTenant() == null && body.owner() == null;
            boolean service = ApplicationConnectionAccess.SERVICE.equals(type);
            if (legacy ? !Boolean.TRUE.equals(body.publicClient())
                    : !service && !ApplicationConnectionAccess.LOGIN.equals(type))
                throw new IllegalArgumentException("A supported application access type is required");
            if (!service && (body.redirectUris() == null || body.redirectUris().isEmpty()))
                throw new IllegalArgumentException("clientId, clientName, redirectUris and scopes are required");
            var callbackUris = body.redirectUris() == null || body.redirectUris().isEmpty() ? List.<String>of() : redirectUris(body.redirectUris());
            var authorizedScopes = scopes(body.scopes());
            JdbcSummerOAuthClientStore.validateApplicationProtocol(type, callbackUris, authorizedScopes);
            var profile = legacy || applicationId != null ? null : application(body.selectedTenant(), body.owner(), type);
            String secret = service ? newSecret() : null;
            var builder = clientRegistration(clientId(body.clientId()), type, callbackUris, authorizedScopes,
                    secret == null ? null : passwords.encode(secret));
            RegisteredClient client = applicationId == null ? builder.clientName(clientName(body.clientName())).build()
                    : clients.configureApplication(applicationId, builder, type, secret);
            var response = new LinkedHashMap<String, Object>(Map.of("clientId", client.getClientId(), "status", "ACTIVE"));
            if (applicationId != null) response.put("applicationId", applicationId);
            else if (legacy) clients.register(client);
            else response.put("applicationId", clients.registerApplication(client, profile, secret));
            audit.record("oauth_client_created", authentication.getName(), Map.of("clientId", client.getClientId(), "requestId", requestId.currentRequestId(), "publicClient", !service));
            return clientResponse(HttpStatus.CREATED, response, secret);
        } catch (SummerException e) {
            if (e.returnCode() != OAuthManagementReturnCode.CLIENT_EXISTS) throw e;
            recordFailure(e, authentication);
            throw e;
        } catch (IllegalArgumentException e) {
            SummerException failure = SummerException.withMessage(OAuthManagementReturnCode.CLIENT_INVALID, e.getMessage(), e);
            recordFailure(failure, authentication);
            throw failure;
        }
    }

    private RegisteredClient.Builder clientRegistration(String clientId, String type, List<String> callbacks,
                                                        List<String> scopes, String encodedSecret) {
        boolean service = ApplicationConnectionAccess.SERVICE.equals(type) || ApplicationConnectionAccess.MANAGED.equals(type);
        var builder = RegisteredClient.withId(UUID.randomUUID().toString()).clientId(clientId)
                .clientAuthenticationMethod(service ? ClientAuthenticationMethod.CLIENT_SECRET_BASIC : ClientAuthenticationMethod.NONE)
                .authorizationGrantType(service ? AuthorizationGrantType.CLIENT_CREDENTIALS : AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUris(values -> values.addAll(callbacks))
                .scopes(values -> values.addAll(scopes));
        var settings = ClientSettings.builder().requireProofKey(!service || !callbacks.isEmpty()).requireAuthorizationConsent(false);
        if (type != null) settings.setting(ApplicationConnectionAccess.TYPE_SETTING, type);
        if (service) builder.clientSecret(encodedSecret);
        return builder.clientSettings(settings.build());
    }

    private static String applicationId(String raw) {
        if (raw.length() != 36 || !UUID.fromString(raw).toString().equals(raw))
            throw new IllegalArgumentException("Invalid application ID");
        return raw;
    }

    @Field(param = "clientId", style = "requestTextStyle")
    @Field(param = "status", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "clientName", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "redirectUris", required = false, nullable = true, style = "requestStringsStyle")
    @Field(param = "scopes", required = false, nullable = true, style = "requestStringsStyle")
    @Field(param = "version", required = false, nullable = true, style = "requestIntegerStyle")
    @Field(param = "tenantId", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "enterpriseId", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "owner", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "rotateSecret", required = false, nullable = true, style = "booleanStyle")
    @PatchMapping("/api/security/oauth-clients/{clientId}")
    @PreAuthorize("hasAuthority('SCOPE_security.oauth-client.write')")
    ResponseEntity<ApiResponse<Map<String, Object>>> changeStatus(@PathVariable String clientId,
                                                                   @RequestBody UpdateRequest body,
                                                                   Authentication authentication) {
        try {
            if (blank(clientId) || body == null || body.version() < 1) throw new IllegalArgumentException("version is required");
            var profile = body.selectedTenant() == null && body.owner() == null ? null
                    : application(body.selectedTenant(), body.owner(), "LEGACY");
            String secret = Boolean.TRUE.equals(body.rotateSecret()) ? newSecret() : null;
            if (body.status() == null && body.clientName() == null && body.redirectUris() == null && body.scopes() == null
                    && profile == null && secret == null)
                throw new IllegalArgumentException("at least one client field is required");
            Map<String, Object> result = clients.updateManagement(clientId,
                    body.status() == null ? null : body.status().trim().toUpperCase(java.util.Locale.ROOT),
                    body.clientName() == null ? null : clientName(body.clientName()),
                    body.redirectUris() == null ? null : redirectUris(body.redirectUris()),
                    body.scopes() == null ? null : scopes(body.scopes()), body.version(), profile,
                    secret == null ? null : passwords.encode(secret), secret);
            audit.record(secret == null ? "oauth_client_updated" : "oauth_client_credential_rotated", authentication.getName(),
                    Map.of("clientId", clientId, "version", result.get("version"), "requestId", requestId.currentRequestId()));
            return clientResponse(HttpStatus.OK, result, secret);
        } catch (SummerException e) {
            if (e.returnCode() != com.abluepoint.summer.sample.error.SampleTransportReturnCode.OAUTH_CLIENT_VERSION_CONFLICT
                    && e.returnCode() != OAuthManagementReturnCode.CLIENT_NOT_FOUND) throw e;
            recordFailure(e, authentication);
            throw e;
        } catch (IllegalArgumentException e) {
            SummerException failure = SummerException.withMessage(OAuthManagementReturnCode.CLIENT_INVALID, e.getMessage(), e);
            recordFailure(failure, authentication);
            throw failure;
        }
    }

    private ResponseEntity<ApiResponse<Map<String, Object>>> clientResponse(HttpStatus status, Map<String, Object> values, String secret) {
        var response = ResponseEntity.status(status).header("X-Request-Id", requestId.currentRequestId());
        if (secret == null) return response.body(ApiResponse.success(values, requestId.currentRequestId()));
        var disclosed = new LinkedHashMap<>(values);
        disclosed.put("clientSecret", secret);
        return response.cacheControl(CacheControl.noStore()).body(ApiResponse.success(disclosed, requestId.currentRequestId()));
    }

    private String newSecret() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static JdbcSummerOAuthClientStore.ApplicationDetails application(String enterpriseId, String owner, String type) {
        if (blank(enterpriseId) || enterpriseId.trim().length() > 64 || enterpriseId.chars().anyMatch(Character::isISOControl)
                || blank(owner) || owner.trim().length() > 200 || owner.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("A valid enterprise ID and owner are required");
        return new JdbcSummerOAuthClientStore.ApplicationDetails(enterpriseId.trim(), owner.trim(), type);
    }

    @GetMapping("/api/security/oauth-consents")
    @PreAuthorize("hasAuthority('SCOPE_security.oauth-client.read')")
    ResponseEntity<ApiResponse<Map<String, Object>>> listConsents(Authentication authentication) {
        List<Map<String, Object>> items = clientsConsents();
        audit.record("oauth_consent_metadata_read", authentication.getName(), Map.of("count", items.size(), "requestId", requestId.currentRequestId()));
        return ok(Map.of("items", items));
    }

    @Field(param = "clientId", style = "requestTextStyle")
    @Field(param = "principalName", style = "requestTextStyle")
    @DeleteMapping("/api/security/oauth-consents/{clientId}/{principalName}")
    @PreAuthorize("hasAuthority('SCOPE_security.oauth-client.write')")
    ResponseEntity<ApiResponse<Map<String, Object>>> revokeConsent(@PathVariable String clientId,
                                                                    @PathVariable String principalName,
                                                                    Authentication authentication) {
        OAuth2AuthorizationConsent consent = consents.findById(clientId, principalName);
        if (consent == null) {
            SummerException failure = SummerException.withMessage(OAuthManagementReturnCode.CONSENT_NOT_FOUND, "Authorization consent was not found");
            recordFailure(failure, authentication);
            throw failure;
        }
        consents.remove(consent);
        audit.record("oauth_consent_revoked", authentication.getName(), Map.of("clientId", clientId, "principal", principalName, "requestId", requestId.currentRequestId()));
        return ok(Map.of("clientId", clientId, "principalName", principalName, "status", "REVOKED"));
    }

    private List<Map<String, Object>> clientsConsents() {
        return clients.managementConsents();
    }

    private <T> ResponseEntity<ApiResponse<T>> ok(T value) {
        return ResponseEntity.ok().header("X-Request-Id", requestId.currentRequestId()).body(ApiResponse.success(value, requestId.currentRequestId()));
    }

    @Override
    public FieldValidationException mapFieldFailure(String action, FieldValidationException failure) {
        if (!"create".equals(action) && !"changeStatus".equals(action)) return failure;
        String field = failure.violations().getFirst().field();
        if (!"redirectUris".equals(field) && !"scopes".equals(field)) return failure;
        var invalid = new FieldValidationException(OAuthManagementReturnCode.CLIENT_INVALID, failure.violations(),
                field + " must contain non-empty values", null);
        recordFailure(invalid, SecurityContextHolder.getContext().getAuthentication());
        return invalid;
    }

    private void recordFailure(SummerException failure, Authentication authentication) {
        audit.record("oauth_management_failed", authentication == null ? "unknown" : authentication.getName(),
                Map.of("code", failure.returnCode().messageKey(), "requestId", requestId.currentRequestId()));
    }

    private static boolean blank(String value) { return value == null || value.isBlank(); }
    private static String clientId(String value) {
        if (blank(value) || value.trim().length() > 100 || value.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("clientId must contain 1 to 100 characters without control characters");
        return value.trim();
    }

    private static String clientName(String value) {
        if (blank(value) || value.trim().length() > 200 || value.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("clientName must contain 1 to 200 characters without control characters");
        return value.trim();
    }

    private static List<String> values(List<String> value, String field, int maxLength) {
        if (value.isEmpty() || value.stream().anyMatch(v -> v == null || v.isBlank()))
            throw new IllegalArgumentException(field + " must contain non-empty values");
        List<String> result = value.stream().map(String::trim).distinct().toList();
        if (String.join(",", result).length() > maxLength)
            throw new IllegalArgumentException(field + " exceeds the storage limit");
        return result;
    }

    private static List<String> redirectUris(List<String> values) {
        List<String> result = values(values, "redirectUris", 2000);
        for (String value : result) {
            URI uri;
            try { uri = URI.create(value); }
            catch (IllegalArgumentException e) { throw new IllegalArgumentException("redirectUris must contain valid absolute URIs"); }
            boolean loopback = java.util.Set.of("localhost", "127.0.0.1", "::1", "[::1]").contains(String.valueOf(uri.getHost()));
            if (uri.getHost() == null || uri.getRawFragment() != null || uri.getRawUserInfo() != null
                    || uri.getPort() == 0 || uri.getPort() > 65535 || value.contains("*") || value.contains(",")
                    || !("https".equalsIgnoreCase(uri.getScheme()) || (loopback && "http".equalsIgnoreCase(uri.getScheme()))))
                throw new IllegalArgumentException("redirectUris require HTTPS (HTTP is allowed only for loopback), without fragments, user info, wildcards or commas");
        }
        return result;
    }

    private static List<String> scopes(List<String> values) {
        List<String> result = values(values, "scopes", 4096);
        if (result.stream().anyMatch(v -> v.chars().anyMatch(c -> c < 0x21 || c > 0x7e || c == '"' || c == 0x5c || c == ',')))
            throw new IllegalArgumentException("scopes must be individual OAuth scope tokens without commas");
        return result;
    }

    private static String selectedTenant(String tenantId, String legacy) {
        if (tenantId != null && legacy != null && !tenantId.equals(legacy))
            throw new IllegalArgumentException("Conflicting tenant identifiers");
        return tenantId == null ? legacy : tenantId;
    }

    record ClientRequest(String clientId, String clientName, Boolean publicClient, List<String> redirectUris,
                         List<String> scopes, String accessType, String tenantId, String enterpriseId, String owner, String applicationId) {
        String selectedTenant() { return OAuthClientManagementController.selectedTenant(tenantId, enterpriseId); }
    }
    record UpdateRequest(String status, String clientName, List<String> redirectUris, List<String> scopes, int version,
                         String tenantId, String enterpriseId, String owner, Boolean rotateSecret) {
        String selectedTenant() { return OAuthClientManagementController.selectedTenant(tenantId, enterpriseId); }
    }
    record SecurityRequest(long version, String ipAllowlist, String redirectUris, String inAppLoginUrls) {}
    record PermissionsRequest(long version, String permissionIds) {}
}
