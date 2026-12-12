package com.abluepoint.summer.sample.authorization;

import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.error.SampleTransportErrorCode;
import com.abluepoint.summer.sample.authorization.application.permission.PermissionService;
import com.abluepoint.summer.sample.storage.FileStoragePolicies;
import com.abluepoint.summer.sample.storage.FileStoragePolicies.ApplicationIconLocation;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;

import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.security.oauth2.server.authorization.client.JdbcRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.encrypt.Encryptors;
import org.springframework.security.crypto.encrypt.TextEncryptor;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;

import java.util.LinkedHashMap;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** JDBC registered-client store with a narrow, redacted management projection. */
class JdbcSummerOAuthClientStore extends JdbcRegisteredClientRepository
        implements com.abluepoint.summer.security.autoconfigure.storage.SummerOAuthClientStore {
    private static final String BUILT_IN_CLIENT = "summer-ui";
    private static final String DEFAULT_PROFILE_PERMISSION = "application-api-profile";
    private final JdbcOperations jdbc;
    private final FileStoragePolicies storagePolicies;
    private final PermissionService permissions;
    private final String masterKey;
    private final ApplicationProxy proxy;

    JdbcSummerOAuthClientStore(JdbcOperations jdbc, FileStoragePolicies storagePolicies, PermissionService permissions,
                               String masterKey, ApplicationProxy proxy) {
        super(jdbc);
        this.jdbc = jdbc;
        this.storagePolicies = storagePolicies;
        this.permissions = permissions;
        this.masterKey = masterKey;
        this.proxy = proxy;
    }

    @Override
    public RegisteredClient findById(String id) {
        RegisteredClient client = super.findById(id);
        return client == null || isEnabled(client.getClientId()) ? client : null;
    }

    @Override
    public RegisteredClient findByClientId(String clientId) {
        RegisteredClient client = super.findByClientId(clientId);
        return client == null || isEnabled(clientId) ? client : null;
    }

    boolean isRegistered(String clientId) {
        // Protocol lookups intentionally hide disabled clients; startup must still see them.
        return super.findByClientId(clientId) != null;
    }

    void register(RegisteredClient client) {
        requireEditable(client.getClientId());
        if (isRegistered(client.getClientId())) throw SummerException.withMessage(OAuthManagementErrorCode.CLIENT_EXISTS, "Client ID already exists");
        try {
            super.save(client);
        } catch (IllegalArgumentException | org.springframework.dao.DataIntegrityViolationException failure) {
            if (isRegistered(client.getClientId())) throw SummerException.withMessage(OAuthManagementErrorCode.CLIENT_EXISTS, "Client ID already exists", failure);
            throw failure;
        }
    }

    @Transactional
    public String registerApplication(RegisteredClient client, ApplicationDetails application) {
        return registerApplication(client, application, null);
    }

    @Transactional
    public String registerApplication(RegisteredClient client, ApplicationDetails application, String secret) {
        requireActiveEnterprise(application.enterpriseId());
        register(client);
        return attachApplication(client, application, secret);
    }

    List<ApplicationProfile> applications() {
        return jdbc.query("""
                select application_id, enterprise_id, name, owner_name, description, service_url, icon_png, profile_version,
                       icon_repository_id, icon_key, in_app_login_urls, service_path
                from summer_application_connection where deleted_at is null order by name, application_id
                """, (row, number) -> new ApplicationProfileRow(row.getString("application_id"),
                row.getString("enterprise_id"), row.getString("name"), row.getString("owner_name"),
                row.getString("description"), row.getString("service_url"), row.getString("in_app_login_urls"),
                row.getString("service_path"), row.getLong("profile_version"), row.getBytes("icon_png"),
                new ApplicationIconLocation(row.getString("icon_repository_id"), row.getString("icon_key"))))
                .stream().map(row -> {
                    byte[] icon = row.iconLocation().repositoryId() == null ? row.inlineIcon()
                            : storagePolicies.readApplicationIcon(row.iconLocation());
                    return new ApplicationProfile(row.id(), row.enterpriseId(), row.name(), row.owner(),
                            row.description(), row.serviceUrl(), icon == null ? null : "data:image/png;base64," + Base64.getEncoder().encodeToString(icon),
                            row.version(), ApplicationSecuritySettings.entries(row.inAppLoginUrls()).stream().findFirst().orElse(null),
                            row.servicePath(), row.servicePath() == null ? null : proxy.protocol(row.id(), row.serviceUrl()));
                }).toList();
    }

    private record ApplicationProfileRow(String id, String enterpriseId, String name, String owner,
            String description, String serviceUrl, String inAppLoginUrls, String servicePath, long version,
            byte[] inlineIcon, ApplicationIconLocation iconLocation) {}

    @Transactional
    public String createApplication(String enterpriseId, String name, String creator, String description, String serviceUrl,
                                    byte[] icon, RegisteredClient client, String accessType, String secret, String servicePath) {
        if (servicePath != null) proxy.upstream(serviceUrl);
        requireActiveEnterprise(enterpriseId);
        if (jdbc.queryForList("""
                select member_id from summer_enterprise_member
                where enterprise_id=? and subject=? and status='ACTIVE' for update
                """, String.class, enterpriseId, creator).isEmpty())
            throw new AccessDeniedException("Active enterprise membership is required to create an application");
        if (client != null) register(client);
        String id = UUID.randomUUID().toString();
        var location = storeIcon(icon);
        writeApplication("""
                insert into summer_application_connection
                    (application_id, enterprise_id, name, owner_name, description, service_url, icon_png, icon_repository_id, icon_key,
                     access_type, registered_client_id, client_secret_ciphertext, permissions_configured, service_path)
                values (?,?,?,?,?,nullif(?, ''),?,?,?,?,?,?,?,?)
                """, id, enterpriseId, name, creator, description, serviceUrl, location.repositoryId() == null ? icon : null,
                location.repositoryId(), location.key(), accessType, client == null ? null : client.getId(),
                secret == null ? null : secretEncryptor(id).encrypt(secret), client != null && managedClient(client), servicePath);
        return id;
    }

    @Transactional
    public long updateApplication(String id, long version, String name, String description, String serviceUrl,
                                  String servicePath, byte[] icon, boolean removeIcon) {
        var application = requireApplication(id);
        requireProfileVersion(application, version);
        boolean proxied = application.get("service_path") != null;
        if (!proxied && servicePath != null) throw new IllegalArgumentException("Only login proxy applications accept a service path");
        if (proxied && serviceUrl != null) proxy.upstream(serviceUrl);
        boolean changeIcon = removeIcon || icon != null;
        var location = storeIcon(icon);
        writeApplication("""
                update summer_application_connection set name=?, description=?,
                    service_url=case when ? then nullif(?, '') else service_url end,
                    service_path=coalesce(?, service_path),
                    icon_png=case when ? then ? else icon_png end,
                    icon_repository_id=case when ? then ? else icon_repository_id end,
                    icon_key=case when ? then ? else icon_key end,
                    profile_version=profile_version+1
                where application_id=?
                """, name, description, serviceUrl != null, serviceUrl, servicePath, changeIcon, location.repositoryId() == null ? icon : null,
                changeIcon, location.repositoryId(), changeIcon, location.key(), id);
        if (changeIcon && application.get("icon_repository_id") instanceof String repositoryId) {
            storagePolicies.removeApplicationIconAfterCommit(
                    new ApplicationIconLocation(repositoryId, (String) application.get("icon_key")));
        }
        return version + 1;
    }

    private void writeApplication(String sql, Object... parameters) {
        try {
            jdbc.update(sql, parameters);
        } catch (DuplicateKeyException conflict) {
            throw new SummerException(OAuthManagementErrorCode.SERVICE_PATH_EXISTS);
        }
    }

    ApplicationProxy.Route proxyRoute(String servicePath, String subject) {
        return jdbc.query("""
                select a.application_id, a.service_url, e.status, m.member_id
                from summer_application_connection a
                join summer_enterprise e on e.enterprise_id=a.enterprise_id
                left join summer_enterprise_member m on m.enterprise_id=e.enterprise_id
                    and m.subject=? and m.status='ACTIVE'
                where a.service_path=? and a.deleted_at is null
                """, (row, number) -> new ApplicationProxy.Route(row.getString("application_id"), row.getString("service_url"),
                "ACTIVE".equals(row.getString("status")) && row.getString("member_id") != null), subject, servicePath)
                .stream().findFirst().orElse(null);
    }

    @Transactional
    public void deleteApplication(String id, long version) {
        var application = requireApplication(id);
        requireProfileVersion(application, version);
        if (application.get("registered_client_id") instanceof String registeredId) {
            var client = super.findById(registeredId);
            if (client != null) requireEditable(client.getClientId());
        }
        jdbc.update("""
                update summer_application_connection set deleted_at=current_timestamp, profile_version=profile_version+1,
                    icon_png=null, icon_repository_id=null, icon_key=null, client_secret_ciphertext=null, service_path=null where application_id=?
                """, id);
        jdbc.update("delete from summer_application_permission where application_id=?", id);
        if (application.get("icon_repository_id") instanceof String repositoryId) {
            storagePolicies.removeApplicationIconAfterCommit(
                    new ApplicationIconLocation(repositoryId, (String) application.get("icon_key")));
        }
    }

    private static void requireProfileVersion(Map<String, Object> application, long expected) {
        if (((Number) application.get("profile_version")).longValue() != expected)
            throw SummerException.withMessage(SampleTransportErrorCode.OAUTH_CLIENT_VERSION_CONFLICT,
                    "Application profile has changed; reload before retrying");
    }

    @Transactional
    public Map<String, Object> credentials(String id) {
        var application = requireApplication(id);
        var client = applicationClient(application);
        if (client == null) return Map.of();
        requireEditable(client.getClientId());
        if (application.get("client_secret_ciphertext") instanceof String encrypted)
            return Map.of("clientId", client.getClientId(), "clientSecret", secretEncryptor(id).decrypt(encrypted));
        return Map.of("clientId", client.getClientId());
    }

    @Transactional
    public String rotateApplicationSecret(String id, long version, RegisteredClient.Builder initial,
                                          String secret, String encodedSecret) {
        var application = requireApplication(id);
        requireProfileVersion(application, version);
        rejectProxyCredentials(application);
        String encrypted = secretEncryptor(id).encrypt(secret);
        var current = applicationClient(application);
        if (current == null) {
            requireActiveEnterprise((String) application.get("enterprise_id"));
            current = initial.clientName((String) application.get("name")).build();
            register(current);
            jdbc.update("""
                    update summer_application_connection set access_type='SERVICE', registered_client_id=?,
                        permissions_configured=true where application_id=?
                    """, current.getId(), id);
        } else {
            requireEditable(current.getClientId());
            if (!hasServiceGrant(current)) {
                jdbc.update("update summer_application_connection set permissions_configured=true where application_id=?", id);
            }
            var settings = ClientSettings.withSettings(current.getClientSettings().getSettings())
                    .setting(ApplicationConnectionAccess.TYPE_SETTING, ApplicationConnectionAccess.MANAGED).build();
            super.save(RegisteredClient.from(current).clientSecret(encodedSecret).clientSecretExpiresAt(null)
                    .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                    .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                    .scope(ApplicationConnectionAccess.SERVICE_SCOPE).clientSettings(settings).build());
            bumpClientVersion(current.getClientId());
        }
        jdbc.update("""
                update summer_application_connection set client_secret_ciphertext=?,profile_version=profile_version+1
                where application_id=?
                """, encrypted, id);
        return current.getClientId();
    }

    @Transactional
    public Map<String, Object> securitySettings(String id) {
        var application = requireApplication(id);
        var client = applicationClient(application);
        return Map.of("version", application.get("profile_version"),
                "ipAllowlist", ApplicationSecuritySettings.entries((String) application.get("ip_allowlist")),
                "redirectUris", client == null ? List.of() : client.getRedirectUris().stream().sorted().toList(),
                "inAppLoginUrls", ApplicationSecuritySettings.entries((String) application.get("in_app_login_urls")));
    }

    @Transactional
    public void updateSecuritySettings(String id, long version, ApplicationSecuritySettings settings) {
        var application = requireApplication(id);
        requireProfileVersion(application, version);
        var client = applicationClient(application);
        if (client == null && !settings.redirectUris().isEmpty())
            throw new IllegalArgumentException("请先生成应用凭据，再配置重定向 URL");
        if (client != null && !client.getRedirectUris().equals(Set.copyOf(settings.redirectUris()))) {
            requireEditable(client.getClientId());
            boolean hasCallbacks = !settings.redirectUris().isEmpty();
            boolean service = hasServiceGrant(client);
            if (!service && !hasCallbacks) throw new IllegalArgumentException("公开登录应用至少需要一个重定向 URL");
            var builder = RegisteredClient.from(client).redirectUris(uris -> {
                uris.clear();
                uris.addAll(settings.redirectUris());
            });
            builder.authorizationGrantTypes(grants -> {
                if (hasCallbacks) grants.add(AuthorizationGrantType.AUTHORIZATION_CODE);
                else grants.remove(AuthorizationGrantType.AUTHORIZATION_CODE);
            });
            if (hasCallbacks) builder.scope("openid").scope("profile");
            var clientSettings = ClientSettings.withSettings(client.getClientSettings().getSettings()).requireProofKey(hasCallbacks);
            if (service) {
                clientSettings.setting(ApplicationConnectionAccess.TYPE_SETTING, ApplicationConnectionAccess.MANAGED);
                if (!hasCallbacks) builder.scopes(scopes -> scopes.removeAll(Set.of("openid", "profile")));
            }
            builder.clientSettings(clientSettings.build());
            super.save(builder.build());
            bumpClientVersion(client.getClientId());
        }
        jdbc.update("""
                update summer_application_connection set ip_allowlist=?,in_app_login_urls=?,profile_version=profile_version+1
                where application_id=?
                """, String.join("\n", settings.ipAllowlist()), String.join("\n", settings.inAppLoginUrls()), id);
    }

    @Transactional
    public Map<String, Object> applicationPermissions(String id) {
        var application = requireApplication(id);
        boolean legacy = usesDefaultPermission(application);
        var assignable = assignablePermissions();
        var selected = selectedPermissions(id, legacy);
        var visible = new HashSet<>(assignable);
        visible.addAll(selected);
        var catalog = permissions.businessPermissionSelection(Domain.platform(), visible);
        var groupNames = new LinkedHashMap<Object, Object>();
        for (var group : catalog.groups()) groupNames.put(group.get("groupId"), group.get("name"));
        var choices = catalog.permissions().stream().map(permission -> {
            var choice = new LinkedHashMap<>(permission);
            choice.put("groupName", groupNames.get(permission.get("groupId")));
            return choice;
        }).toList();
        return Map.of("version", application.get("profile_version"), "choices", choices,
                "groups", catalog.groups(), "assignablePermissionIds", assignable,
                "permissionIds", choices.stream().map(choice -> (String) choice.get("permissionId"))
                        .filter(permissionId -> selected.contains(permissionId) && (!legacy || assignable.contains(permissionId)))
                        .toList(), "legacyProfileAccess", legacy);
    }

    @Transactional
    public void updateApplicationPermissions(String id, long version, List<String> permissionIds) {
        jdbc.queryForList("select revision from summer_authorization_domain where domain_key=? for update", Domain.platform().key());
        var application = requireApplication(id);
        requireProfileVersion(application, version);
        var allowed = new HashSet<>(assignablePermissions());
        allowed.addAll(storedPermissions(id));
        if (!allowed.containsAll(permissionIds)) throw new IllegalArgumentException("新增授权须选择已启用且关联应用接口的业务权限");
        jdbc.update("delete from summer_application_permission where application_id=?", id);
        for (String permission : permissionIds) {
            jdbc.update("insert into summer_application_permission values (?, 'PLATFORM:platform', ?)", id, permission);
        }
        jdbc.update("""
                update summer_application_connection set permissions_configured=true,profile_version=profile_version+1 where application_id=?
                """, id);
    }

    private List<String> assignablePermissions() {
        return jdbc.queryForList("""
                select distinct p.permission_id
                from summer_permission p
                join summer_permission_resource x on x.domain_key=p.domain_key and x.permission_id=p.permission_id
                join summer_interface_resource r on r.resource_id=x.resource_id
                where p.domain_key=? and p.status='ACTIVE' and p.type<>'DATA'
                  and x.resource_type='INTERFACE' and r.active=true and r.configurable=true and r.source='MVC'
                  and r.application_id='application' and r.domain_kind='ENTERPRISE' and r.http_method='GET'
                  and r.normalized_path=?
                  and r.handler_provenance like 'com.abluepoint.summer.sample.authorization.OAuthClientManagementController@%'
                order by p.permission_id
                """, String.class, Domain.platform().key(), ApplicationConnectionAccess.SERVICE_PATH);
    }

    private List<String> storedPermissions(String id) {
        return jdbc.queryForList("select permission_id from summer_application_permission where application_id=? order by permission_id",
                String.class, id);
    }

    private List<String> selectedPermissions(String id, boolean legacy) {
        return legacy ? List.of(DEFAULT_PROFILE_PERMISSION) : storedPermissions(id);
    }

    private boolean usesDefaultPermission(Map<String, Object> application) {
        return !Boolean.TRUE.equals(application.get("permissions_configured")) && hasServiceGrant(applicationClient(application));
    }

    private RegisteredClient applicationClient(Map<String, Object> application) {
        return application.get("registered_client_id") instanceof String registeredId ? super.findById(registeredId) : null;
    }

    private static boolean hasServiceGrant(RegisteredClient client) {
        return client != null && client.getAuthorizationGrantTypes().contains(AuthorizationGrantType.CLIENT_CREDENTIALS);
    }

    private static boolean managedClient(RegisteredClient client) {
        return ApplicationConnectionAccess.MANAGED.equals(client.getClientSettings().getSetting(ApplicationConnectionAccess.TYPE_SETTING));
    }

    private TextEncryptor secretEncryptor(String applicationId) {
        if (masterKey.isBlank()) throw SummerException.withMessage(SampleTransportErrorCode.DEPENDENCY_UNAVAILABLE,
                "应用凭据加密主密钥尚未配置");
        return Encryptors.delux(masterKey, applicationId.replace("-", ""));
    }

    private void bumpClientVersion(String clientId) {
        if (jdbc.update("update summer_oauth_client_status set version=version+1,updated_at=current_timestamp where client_id=?", clientId) == 0) {
            jdbc.update("insert into summer_oauth_client_status(client_id,status,version,updated_at) values(?,'ACTIVE',2,current_timestamp)", clientId);
        }
    }

    private ApplicationIconLocation storeIcon(byte[] icon) {
        var location = icon == null ? null : storagePolicies.storeApplicationIcon(icon);
        return location == null ? new ApplicationIconLocation(null, null) : location;
    }

    @Transactional
    public RegisteredClient configureApplication(String id, RegisteredClient.Builder builder, String accessType, String secret) {
        var application = requireApplication(id);
        rejectProxyCredentials(application);
        if (application.get("registered_client_id") != null)
            throw new SummerException(OAuthManagementErrorCode.APPLICATION_CONFIGURED);
        requireActiveEnterprise((String) application.get("enterprise_id"));
        RegisteredClient client = builder.clientName((String) application.get("name")).build();
        register(client);
        jdbc.update("""
                update summer_application_connection set access_type=?, registered_client_id=?,client_secret_ciphertext=?,
                    profile_version=profile_version+1 where application_id=?
                """, accessType, client.getId(), secret == null ? null : secretEncryptor(id).encrypt(secret), id);
        return client;
    }

    private Map<String, Object> requireApplication(String id) {
        return jdbc.queryForList("""
                select enterprise_id, name, registered_client_id, profile_version, icon_repository_id, icon_key,
                       client_secret_ciphertext, ip_allowlist, in_app_login_urls, permissions_configured, service_path
                from summer_application_connection
                where application_id=? and deleted_at is null for update
                """, id).stream().findFirst().orElseThrow(() -> new SummerException(OAuthManagementErrorCode.APPLICATION_NOT_FOUND));
    }

    private static void rejectProxyCredentials(Map<String, Object> application) {
        if (application.get("service_path") != null)
            throw SummerException.withMessage(OAuthManagementErrorCode.CLIENT_INVALID, "登录转发应用使用 Summer 会话");
    }

    private String attachApplication(RegisteredClient client, ApplicationDetails application) {
        return attachApplication(client, application, null);
    }

    private String attachApplication(RegisteredClient client, ApplicationDetails application, String secret) {
        String applicationId = UUID.randomUUID().toString();
        jdbc.update("""
                insert into summer_application_connection
                    (application_id, enterprise_id, name, owner_name, access_type, registered_client_id, client_secret_ciphertext)
                values (?, ?, ?, ?, ?, ?, ?)
                """, applicationId, application.enterpriseId(), client.getClientName(), application.owner(),
                application.accessType(), client.getId(), secret == null ? null : secretEncryptor(applicationId).encrypt(secret));
        return applicationId;
    }

    private void requireActiveEnterprise(String enterpriseId) {
        if (jdbc.queryForList("select enterprise_id from summer_enterprise where enterprise_id=? and status='ACTIVE' for update",
                String.class, enterpriseId).size() != 1) {
            throw new IllegalArgumentException("An active enterprise is required");
        }
    }

    private static void requireEditable(String clientId) {
        if (BUILT_IN_CLIENT.equalsIgnoreCase(clientId)) throw new AccessDeniedException("The built-in client is read-only");
    }

    List<Map<String, Object>> managementProjection() {
        return jdbc.query("""
                select c.client_id, c.client_name, c.client_authentication_methods,
                       c.authorization_grant_types, c.redirect_uris, c.post_logout_redirect_uris,
                       c.scopes, coalesce(s.status, 'ACTIVE') as status, coalesce(s.version, 1) as version,
                       a.application_id, a.enterprise_id, a.owner_name, a.access_type, a.client_secret_ciphertext is not null as has_secret
                  from oauth2_registered_client c
                  left join summer_oauth_client_status s on s.client_id = c.client_id
                  left join summer_application_connection a on a.registered_client_id = c.id
                 where a.deleted_at is null
                 order by c.client_id
                """, (rs, row) -> {
            var item = new LinkedHashMap<String, Object>(Map.of(
                "clientId", rs.getString("client_id"),
                "clientName", rs.getString("client_name"),
                "authenticationMethods", split(rs.getString("client_authentication_methods")),
                "grantTypes", split(rs.getString("authorization_grant_types")),
                "redirectUris", split(rs.getString("redirect_uris")),
                "postLogoutRedirectUris", split(rs.getString("post_logout_redirect_uris")),
                "scopes", split(rs.getString("scopes")),
                "status", rs.getString("status"),
                "version", rs.getInt("version")));
            item.put("builtIn", BUILT_IN_CLIENT.equalsIgnoreCase(rs.getString("client_id")));
            if (rs.getString("application_id") != null) {
                item.put("applicationId", rs.getString("application_id"));
                item.put("enterpriseId", rs.getString("enterprise_id"));
                item.put("owner", rs.getString("owner_name"));
                item.put("accessType", rs.getString("access_type"));
                item.put("hasSecret", rs.getBoolean("has_secret"));
            }
            return item;
        });
    }

    List<Map<String, Object>> managementConsents() {
        return jdbc.query("""
                select c.registered_client_id, c.principal_name, c.authorities from oauth2_authorization_consent c
                left join summer_application_connection a on a.registered_client_id=c.registered_client_id
                where a.deleted_at is null order by c.registered_client_id, c.principal_name
                """,
                (rs, row) -> Map.of("clientId", rs.getString("registered_client_id"),
                        "principalName", rs.getString("principal_name"),
                        "authorities", split(rs.getString("authorities"))));
    }

    /** Serializes status and metadata changes on the immutable registered-client row. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String, Object> updateManagement(String clientId, String status, String clientName,
                                                 List<String> redirectUris, List<String> scopes,
                                                 int expectedVersion, ApplicationDetails application,
                                                 String encodedSecret, String secret) {
        requireEditable(clientId);
        var applications = jdbc.queryForList("""
                select a.application_id,a.deleted_at from summer_application_connection a
                where a.registered_client_id=(select id from oauth2_registered_client where client_id=?) for update
                """, clientId);
        if (applications.stream().anyMatch(row -> row.get("deleted_at") != null))
            throw new SummerException(OAuthManagementErrorCode.CLIENT_NOT_FOUND);
        if (jdbc.queryForList("select id from oauth2_registered_client where client_id=? for update", String.class, clientId).isEmpty())
            throw SummerException.withMessage(OAuthManagementErrorCode.CLIENT_NOT_FOUND, "Client was not found");
        RegisteredClient existing = super.findByClientId(clientId);
        requireEditable(existing.getClientId());
        clientId = existing.getClientId();
        List<Map<String, Object>> states = jdbc.queryForList("select status, version from summer_oauth_client_status where client_id=?", clientId);
        int version = states.isEmpty() ? 1 : ((Number) states.getFirst().get("version")).intValue();
        if (version != expectedVersion) throw SummerException.withMessage(SampleTransportErrorCode.OAUTH_CLIENT_VERSION_CONFLICT, "Client version has changed; reload before retrying");
        String nextStatus = status == null ? (states.isEmpty() ? "ACTIVE" : (String) states.getFirst().get("status")) : status;
        if (!SetOfStatuses.VALUES.contains(nextStatus)) throw new IllegalArgumentException("status must be ACTIVE or DISABLED");
        RegisteredClient.Builder builder = RegisteredClient.from(existing);
        String accessType = existing.getClientSettings().getSetting(ApplicationConnectionAccess.TYPE_SETTING);
        if (encodedSecret != null) {
            if (!ApplicationConnectionAccess.SERVICE.equals(accessType) && !managedClient(existing))
                throw new IllegalArgumentException("Only service connections support credential rotation");
            builder.clientSecret(encodedSecret);
        }
        if (managedClient(existing) && (redirectUris != null || scopes != null))
            throw new IllegalArgumentException("请通过应用安全设置维护重定向 URL");
        validateApplicationProtocol(accessType, redirectUris, scopes);
        if (clientName != null) builder.clientName(clientName);
        if (redirectUris != null) builder.redirectUris(set -> { set.clear(); set.addAll(redirectUris); });
        if (scopes != null) builder.scopes(set -> { set.clear(); set.addAll(scopes); });
        RegisteredClient updated = builder.build();
        super.save(updated);
        if (secret != null && !applications.isEmpty()) {
            String id = (String) applications.getFirst().get("application_id");
            jdbc.update("update summer_application_connection set client_secret_ciphertext=?,profile_version=profile_version+1 where application_id=?",
                    secretEncryptor(id).encrypt(secret), id);
        }
        if (application != null) {
            requireActiveEnterprise(application.enterpriseId());
            List<String> owners = jdbc.queryForList("select enterprise_id from summer_application_connection where registered_client_id=?",
                    String.class, existing.getId());
            if (owners.isEmpty()) attachApplication(updated, application);
            else {
                if (!owners.getFirst().equals(application.enterpriseId()))
                    throw new IllegalArgumentException("The registered enterprise cannot be changed");
                jdbc.update("update summer_application_connection set owner_name=?,profile_version=profile_version+1 where registered_client_id=?",
                        application.owner(), existing.getId());
            }
        }
        if (clientName != null) jdbc.update("update summer_application_connection set name=?,profile_version=profile_version+1 where registered_client_id=?",
                clientName, existing.getId());
        else if (redirectUris != null && !applications.isEmpty())
            jdbc.update("update summer_application_connection set profile_version=profile_version+1 where registered_client_id=?", existing.getId());
        if (states.isEmpty()) {
            jdbc.update("insert into summer_oauth_client_status(client_id,status,version,updated_at) values(?,?,?,current_timestamp)", clientId, nextStatus, version + 1);
        } else {
            jdbc.update("update summer_oauth_client_status set status=?, version=version+1, updated_at=current_timestamp where client_id=?", nextStatus, clientId);
        }
        return Map.of("clientId", clientId, "status", nextStatus, "version", version + 1);
    }

    static void validateApplicationProtocol(String accessType, List<String> redirectUris, List<String> scopes) {
        if (ApplicationConnectionAccess.SERVICE.equals(accessType)) {
            if (redirectUris != null && !redirectUris.isEmpty())
                throw new IllegalArgumentException("A service connection does not accept redirect URIs");
            if (scopes != null && !scopes.equals(List.of(ApplicationConnectionAccess.SERVICE_SCOPE)))
                throw new IllegalArgumentException("The service profile read scope is required");
        }
        if (ApplicationConnectionAccess.LOGIN.equals(accessType) && scopes != null
                && (!scopes.contains("openid") || scopes.contains(ApplicationConnectionAccess.SERVICE_SCOPE)))
            throw new IllegalArgumentException("A login connection requires openid and user scopes");
    }

    Map<String, Object> applicationProfile(String registeredClientId, String enterpriseId, String remoteAddress) {
        var application = jdbc.queryForList("""
                select e.enterprise_id, e.name, e.code,a.application_id,a.ip_allowlist,a.permissions_configured
                from summer_enterprise e
                join summer_application_connection a on a.enterprise_id=e.enterprise_id
                join oauth2_registered_client c on c.id=a.registered_client_id
                left join summer_oauth_client_status s on s.client_id=c.client_id
                where a.registered_client_id=? and a.deleted_at is null and (s.status is null or s.status='ACTIVE')
                  and e.enterprise_id=? and e.status='ACTIVE'
                """, registeredClientId, enterpriseId)
                .stream().findFirst().orElseThrow(() -> new AccessDeniedException("Application scope or enterprise mismatch"));
        if (!ApplicationSecuritySettings.permits((String) application.get("ip_allowlist"), remoteAddress))
            throw new AccessDeniedException("Source IP is not on the application allowlist");
        var selected = selectedPermissions((String) application.get("application_id"),
                !Boolean.TRUE.equals(application.get("permissions_configured")));
        if (selected.stream().noneMatch(new HashSet<>(assignablePermissions())::contains))
            throw new AccessDeniedException("The application does not have the required interface permission");
        return Map.of("enterpriseId", application.get("enterprise_id"), "name", application.get("name"), "code", application.get("code"));
    }

    record ApplicationDetails(String enterpriseId, String owner, String accessType) {}

    record ApplicationProfile(String applicationId, String enterpriseId, String name, String owner,
                              String description, String serviceUrl, String iconUrl, long version, String inAppLoginUrl,
                              String servicePath, String proxyProtocol) {}


    private boolean isEnabled(String clientId) {
        return jdbc.queryForObject("""
                select count(*) from oauth2_registered_client c
                left join summer_oauth_client_status s on s.client_id=c.client_id
                left join summer_application_connection a on a.registered_client_id=c.id
                where c.client_id=? and a.deleted_at is null and (s.status is null or s.status='ACTIVE')
                """, Integer.class, clientId) != 0;
    }

    private static List<String> split(String value) {
        if (value == null || value.isBlank()) return List.of();
        return java.util.Arrays.stream(value.split(",")).map(String::trim).filter(v -> !v.isBlank()).toList();
    }

    private static final class SetOfStatuses {
        private static final java.util.Set<String> VALUES = java.util.Set.of("ACTIVE", "DISABLED");
    }
}
