package com.abluepoint.summer.sample.runtimeconnection;

import org.apache.commons.codec.digest.DigestUtils;
import com.abluepoint.summer.sample.connection.RatholeConnections;
import com.abluepoint.summer.sample.storage.FileIoError;
import com.abluepoint.summer.sample.development.ManagedRuntimeDirectory;
import com.abluepoint.summer.sample.development.ProjectFiles;
import com.abluepoint.summer.sample.development.RemoteCodexChannel;
import com.abluepoint.summer.sample.resource.BusinessResourceAccess;
import com.abluepoint.summer.sample.storage.FileStorageService;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import jakarta.persistence.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HashSet;
import java.util.Set;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Service
@Transactional(readOnly = true)
public class RuntimeConnectionService implements ManagedRuntimeDirectory {
    private static final long OFFLINE_SECONDS = 90;
    private static final SecureRandom RANDOM = new SecureRandom();
    private final EntityManager entities;
    private final BusinessResourceAccess access;
    private static final String REPOSITORY_FOLDERS = "/api/v1/platform/file-storage-policies/repositories/{id}/folders";
    private final ObjectProvider<RuntimeFileRequests> fileRequests;
    private final FileStorageService storage;
    private final TransactionTemplate listRead;
    private final RemoteCodexChannel codexChannel;
    private final RatholeConnections tunnels;

    RuntimeConnectionService(EntityManager entities, BusinessResourceAccess access,
                             ObjectProvider<RuntimeFileRequests> fileRequests, FileStorageService storage,
                             RemoteCodexChannel codexChannel, @org.jspecify.annotations.Nullable RatholeConnections tunnels,
                             PlatformTransactionManager transactions) {
        this.listRead = new TransactionTemplate(transactions);
        this.listRead.setReadOnly(true);
        this.codexChannel = codexChannel;
        this.tunnels = tunnels;
        this.entities = entities;
        this.access = access;
        this.fileRequests = fileRequests;
        this.storage = storage;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    List<View> list(String tenant, Authentication actor) {
        // Finish the independent permission check and audit before borrowing the list connection.
        require(tenant, actor, "enterprise.agent-runtimes.read", "enterprise.agent-runtimes.write");
        return listRead.execute(status -> readList(tenant));
    }

    private record ListedRuntime(RuntimeConnection runtime, String repositoryName) {}

    private List<View> readList(String tenant) {
        Instant now = Instant.now();
        // Only the label of the bound repository belongs in the tenant's runtime view.
        return entities.createQuery("""
                select r, f.name from RuntimeConnection r left join FileRepositoryEntity f on f.id = r.repositoryId
                where r.tenantId = :tenant order by r.createdAt desc, r.id
                """, ListedRuntime.class).setParameter("tenant", tenant).getResultList().stream()
                .map(row -> viewForTransport(row.runtime(), now, row.repositoryName())).toList();
    }

    private String repositoryName(RuntimeConnection runtime) {
        if (runtime.repositoryId == null) return null;
        return entities.createQuery("select f.name from FileRepositoryEntity f where f.id = :id", String.class)
                .setParameter("id", runtime.repositoryId).getSingleResultOrNull();
    }

    @Transactional
    Credential create(String tenant, RuntimeConnectionController.Create input, Authentication actor) {
        requireWrite(tenant, actor);
        String token = token();
        String id = UUID.randomUUID().toString();
        boolean boundAppServer = input.appServerAddress() != null || input.appServerForwardId() != null || input.ratholePairId() != null;
        if (!boundAppServer && (input.name() == null || input.provider() == null)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请配置 App Server 地址或填写运行时名称和类型");
        }
        String name = input.name() == null ? "Codex App Server " + id.substring(0, 8) : input.name().strip();
        String provider = Objects.requireNonNullElse(input.provider(), "CODEX_APP_SERVER");
        var runtime = new RuntimeConnection(id, tenant, name, provider, hash(token), Instant.now());
        if (input.maxConcurrency() != null) runtime.maxConcurrency = input.maxConcurrency();
        runtime.localDirectory = input.localDirectory();
        runtime.localDirectoryConfigured = input.localDirectory() != null;
        if (boundAppServer) {
            configureAppServer(runtime, actor, input.appServerAddress(), input.ratholePairId(), input.appServerForwardId(), false);
            validateAppServerWorkspace(runtime);
        }
        if (input.repositoryId() != null || input.repositoryDirectory() != null) {
            if (input.repositoryId() == null || input.repositoryDirectory() == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择文件存储库及目录");
            }
            if (runtime.localDirectory == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请填写运行时本机绝对目录");
            }
            requireRepositoryDirectory(input.repositoryId(), input.repositoryDirectory(), actor);
            runtime.repositoryId = input.repositoryId();
            runtime.repositoryDirectory = input.repositoryDirectory();
        }
        try {
            entities.persist(runtime);
            entities.flush();
        } catch (org.hibernate.exception.ConstraintViolationException | DataIntegrityViolationException conflict) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "当前企业已有同名运行时");
        }
        return new Credential(viewForTransport(runtime, Instant.now(), repositoryName(runtime)), token);
    }

    @Transactional
    View update(String tenant, String id, RuntimeConnectionController.Status input, Authentication actor) {
        requireWrite(tenant, actor);
        var runtime = owned(tenant, id);
        boolean mapping = input.repositoryId() != null || input.repositoryDirectory() != null;
        boolean clearMapping = Boolean.TRUE.equals(input.clearDirectoryMapping());
        boolean clearLocal = Boolean.TRUE.equals(input.clearLocalDirectory());
        boolean clearAppServer = Boolean.TRUE.equals(input.clearAppServer());
        boolean configureAppServer = input.appServerAddress() != null || input.ratholePairId() != null || input.appServerForwardId() != null;
        if (clearLocal && input.localDirectory() != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不能同时填写和清空运行时本机目录");
        }
        if (mapping && (clearMapping || input.repositoryId() == null || input.repositoryDirectory() == null)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择文件存储库及目录");
        }
        if (input.name() == null && input.enabled() == null && input.maintenance() == null
                && input.maxConcurrency() == null && !mapping && !clearMapping && input.localDirectory() == null && !clearLocal
                && !configureAppServer && !clearAppServer) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请提供要更新的运行时配置");
        }
        if (input.localDirectory() != null || clearLocal) {
            runtime.localDirectory = input.localDirectory();
            runtime.localDirectoryConfigured = !clearLocal;
        }
        if (mapping) {
            requireRepositoryDirectory(input.repositoryId(), input.repositoryDirectory(), actor);
            runtime.repositoryId = input.repositoryId();
            runtime.repositoryDirectory = input.repositoryDirectory();
        } else if (clearMapping) {
            runtime.repositoryId = null;
            runtime.repositoryDirectory = null;
        }
        if (runtime.repositoryId != null && runtime.localDirectory == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请填写运行时本机绝对目录");
        }
        if (input.name() != null) runtime.name = input.name().strip();
        if (input.maxConcurrency() != null) runtime.maxConcurrency = input.maxConcurrency();
        if (configureAppServer || clearAppServer) {
            configureAppServer(runtime, actor, input.appServerAddress(), input.ratholePairId(), input.appServerForwardId(), clearAppServer);
        }
        validateAppServerWorkspace(runtime);
        if (input.maintenance() != null) runtime.maintenance = input.maintenance();
        if (input.enabled() != null && runtime.enabled != input.enabled()) {
            runtime.enabled = input.enabled();
            runtime.lastSeenAt = null;
            invalidateTransport(id);
        }
        try {
            entities.flush();
        } catch (org.hibernate.exception.ConstraintViolationException | DataIntegrityViolationException conflict) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "当前企业已有同名运行时");
        }
        return viewForTransport(runtime, Instant.now(), repositoryName(runtime));
    }

    private void configureAppServer(RuntimeConnection runtime, Authentication actor, String address, String pairId,
                                    String forwardId, boolean clear) {
        if (clear ? address != null || pairId != null || forwardId != null
                : forwardId == null ? address == null : pairId == null || address != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请填写 TCP 地址或选择一条网络转发规则");
        }
        if (!clear && !"CODEX_APP_SERVER".equals(runtime.provider)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "只有 Codex App Server 可配置执行连接");
        }
        if (address != null) portOf(address);
        if (pairId != null) {
            if (!access.requireHttp(Domain.platform(), actor, "GET", "/api/v1/platform/rathole-connections/servers/reviews", "platform.capabilities.read")
                    || !access.requireHttp(Domain.platform(), actor, "GET", "/api/v1/platform/rathole-connections/servers/forwards", "platform.capabilities.read")) {
                throw new AccessDeniedException("rathole 转发规则访问权限不足");
            }
            tunnels.approvedRuntimePair(pairId);
        }
        if (forwardId != null) {
            var selected = tunnels.selectedRuntimeForward(pairId, forwardId, runtime.id);
            if (selected == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择客户端可用的 TCP 转发规则");
            portOf("tcp://" + selected.address());
            // A reported rule remains owned by its existing runtime and keeps accepting reports.
            var reported = runtime.appServerForwardId == null ? appServerForward(runtime) : null;
            if (reported != null && reported.id().equals(forwardId) && Objects.equals(runtime.ratholePairId, pairId)) return;
            boolean used = entities.createQuery("""
                    select count(r) from RuntimeConnection r where r.appServerForwardId=:rule and r.id<>:id
                    """, Long.class).setParameter("rule", forwardId).setParameter("id", runtime.id).getSingleResult() > 0;
            if (used) throw new ResponseStatusException(HttpStatus.CONFLICT, "该转发规则已绑定其他运行时");
        }
        if (Objects.equals(runtime.appServerAddress, address) && Objects.equals(runtime.ratholePairId, pairId)
                && Objects.equals(runtime.appServerForwardId, forwardId)) return;
        if (runtime.ratholePairId != null && runtime.appServerForwardId == null) {
            tunnels.removeRuntimeForward(runtime.ratholePairId, runtime.id);
        }
        runtime.appServerAddress = address;
        runtime.ratholePairId = pairId;
        runtime.appServerForwardId = forwardId;
        if (!clear && runtime.localDirectory == null && codexChannel != null) {
            runtime.localDirectory = codexChannel.defaultWorkspace(runtime.tenantId);
            runtime.localDirectoryConfigured = runtime.localDirectory != null;
        }
        invalidateTransport(runtime.id);
    }

    private static int portOf(String address) {
        if (!address.matches("tcp://127\\.0\\.0\\.1:[0-9]{1,5}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "App Server 地址须为本机环回 TCP 地址");
        }
        int port = URI.create(address).getPort();
        if (port < 1024 || port > 65535) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "App Server 端口超出范围");
        return port;
    }

    private static void validateAppServerWorkspace(RuntimeConnection runtime) {
        if (!hasAppServer(runtime)) return;
        var workspace = Path.of(Objects.toString(runtime.localDirectory, ""));
        if (!workspace.isAbsolute() || workspace.getNameCount() < 2 || !workspace.equals(workspace.normalize())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请填写 App Server 的规范绝对工作目录");
        }
    }

    private static boolean hasAppServer(RuntimeConnection runtime) {
        return runtime.appServerAddress != null || runtime.appServerForwardId != null;
    }

    private RatholeConnections.RuntimeForward appServerForward(RuntimeConnection runtime) {
        if (runtime.ratholePairId == null || tunnels == null) return null;
        return runtime.appServerForwardId == null ? tunnels.runtimeForward(runtime.ratholePairId, runtime.id)
                : tunnels.selectedRuntimeForward(runtime.ratholePairId, runtime.appServerForwardId, runtime.id);
    }

    @Transactional
    RatholeConnections.RuntimeForward reportAppServer(String id, String authorization, String address) {
        var runtime = authenticate(id, authorization, LockModeType.PESSIMISTIC_WRITE);
        requireCodex(runtime);
        if (runtime.ratholePairId == null || runtime.appServerForwardId != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该运行时未使用自动上报的 App Server 转发规则");
        }
        if (!Objects.equals(runtime.appServerAddress, address))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "上报地址与运行时配置不一致");
        return tunnels.reportRuntimeForward(runtime.ratholePairId, id, URI.create(runtime.appServerAddress).getAuthority());
    }

    @Override
    public List<ManagedAppServer> managedAppServers(String tenant) {
        return entities.createQuery("""
                from RuntimeConnection r where r.tenantId=:tenant and (r.appServerAddress is not null or r.appServerForwardId is not null)
                  and r.enabled=true and r.maintenance=false and r.provider='CODEX_APP_SERVER'
                """, RuntimeConnection.class).setParameter("tenant", tenant).getResultList().stream()
                .map(runtime -> {
                    var forward = appServerForward(runtime);
                    if (runtime.ratholePairId != null && forward == null) return null;
                    int port;
                    try {
                        port = portOf(forward == null ? runtime.appServerAddress : "tcp://" + forward.address());
                    } catch (ResponseStatusException invalid) {
                        return null;
                    }
                    return new ManagedAppServer(runtime.id, runtime.ratholePairId, forward == null ? 0 : forward.version(),
                            runtime.localDirectory, runtime.name, runtime.maxConcurrency, port, runtime.tokenHash,
                            runtime.repositoryId, runtime.repositoryDirectory);
                }).filter(Objects::nonNull).toList();
    }

    private void requireRepositoryDirectory(String repositoryId, String folder, Authentication actor) {
        if (!access.requireHttp(Domain.platform(), actor, "GET", REPOSITORY_FOLDERS, "platform.capabilities.read")) {
            throw new AccessDeniedException("文件存储库目录权限不足");
        }
        try {
            storage.repository(repositoryId).list(folder);
        } catch (IOException failure) {
            if (!(FileIoError.reason(failure) instanceof FileStorageService.ReturnCode code)) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "无法检查文件存储库目录");
            }
            HttpStatus status = switch (code) {
                case INVALID_REQUEST, REFUSED -> HttpStatus.BAD_REQUEST;
                case NOT_FOUND -> HttpStatus.NOT_FOUND;
                default -> HttpStatus.SERVICE_UNAVAILABLE;
            };
            throw new ResponseStatusException(status, "无法使用所选文件存储库目录");
        }
    }

    @Transactional
    void delete(String tenant, String id, Authentication actor) {
        requireWrite(tenant, actor);
        var runtime = owned(tenant, id);
        var grants = entities.createQuery("""
                from ProjectFileGrant g where g.tenantId = :tenant and g.key.runtimeId = :runtime
                """, ProjectFileGrant.class)
                .setParameter("tenant", tenant).setParameter("runtime", runtime.id).getResultList();
        grants.forEach(entities::remove);
        if (runtime.ratholePairId != null && runtime.appServerForwardId == null) tunnels.removeRuntimeForward(runtime.ratholePairId, id);
        entities.remove(runtime);
        entities.flush();
        invalidateTransport(runtime.id);
    }

    @Transactional
    Credential rotate(String tenant, String id, Authentication actor) {
        requireWrite(tenant, actor);
        var runtime = owned(tenant, id);
        String token = token();
        runtime.tokenHash = hash(token);
        runtime.lastSeenAt = null;
        invalidateTransport(id);
        return new Credential(view(runtime, Instant.now(), repositoryName(runtime)), token);
    }

    @Transactional
    void checkIn(String id, String authorization, String localDirectory) {
        var runtime = authenticate(id, authorization, LockModeType.PESSIMISTIC_WRITE);
        if (hasAppServer(runtime) || codexChannel != null && codexChannel.acceptsRathole(runtime.tenantId, id)) {
            throw new ResponseStatusException(HttpStatus.GONE, "该运行时通过 rathole 连接");
        }
        runtime.lastSeenAt = Instant.now();
        if (localDirectory != null && !runtime.localDirectoryConfigured) {
            runtime.localDirectory = localDirectory;
        }
    }

    @Transactional
    RuntimeFileRequests.Claim claimFiles(String id, String authorization) {
        var runtime = authenticate(id, authorization, LockModeType.PESSIMISTIC_WRITE);
        return runtime.maintenance ? null : files().claim(fileRuntime(runtime));
    }

    boolean expectsFileResult(String id, String authorization, UUID requestId) {
        var runtime = authenticate(id, authorization, LockModeType.NONE);
        return files().expects(fileRuntime(runtime), requestId);
    }

    @Transactional
    boolean completeFileResult(String id, String authorization, UUID requestId, byte[] result) {
        var runtime = authenticate(id, authorization, LockModeType.PESSIMISTIC_WRITE);
        return files().complete(fileRuntime(runtime), requestId, result);
    }

    // Release the runtime row lock before ProjectFiles waits, including from a transactional caller.
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    RuntimeFileRequests.Work enqueueProjectFiles(ProjectFiles.ProjectRef project, byte[] command)
            throws IOException {
        return files().enqueue(fileRuntime(projectRuntime(project, LockModeType.PESSIMISTIC_WRITE)), command);
    }

    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    void verifyProjectFileRuntime(ProjectFiles.ProjectRef project) throws IOException {
        projectRuntime(project, LockModeType.NONE);
    }

    private RuntimeConnection projectRuntime(ProjectFiles.ProjectRef project, LockModeType lock)
            throws IOException {
        String id = project.runtimeId().toString();
        var runtime = entities.find(RuntimeConnection.class, id, lock);
        if (runtime == null || !id.equals(runtime.id) || !project.tenantId().equals(runtime.tenantId)) {
            throw new AccessDeniedException("项目文件权限不足");
        }
        if (!runtime.enabled) {
            throw ProjectFiles.ReturnCode.RUNTIME_UNAVAILABLE.failure("文件运行时已停用");
        }
        if (runtime.maintenance) {
            throw ProjectFiles.ReturnCode.RUNTIME_UNAVAILABLE.failure("文件运行时正在维护");
        }
        return runtime;
    }

    private RuntimeFileRequests files() {
        RuntimeFileRequests files = fileRequests.getIfAvailable();
        if (files == null) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "文件运行时通道未启用");
        return files;
    }

    private RuntimeConnection authenticate(String id, String authorization, LockModeType lock) {
        if (authorization == null || !authorization.matches("Bearer [A-Za-z0-9_-]{43}"))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "运行时凭据无效");
        var runtime = entities.find(RuntimeConnection.class, id, lock);
        if (runtime == null || !runtime.id.equals(id)
                || !MessageDigest.isEqual(runtime.tokenHash.getBytes(StandardCharsets.US_ASCII),
                                         hash(authorization.substring(7)).getBytes(StandardCharsets.US_ASCII)))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "运行时凭据无效");
        if (!runtime.enabled) throw new AccessDeniedException("运行时连接已停用");
        return runtime;
    }

    public String executionTenant(String id, String authorization) {
        var runtime = authenticate(id, authorization, LockModeType.NONE);
        requireCodex(runtime);
        return runtime.tenantId;
    }

    @Transactional
    public RemoteCodexChannel.Subscription subscribeCodex(String id, String authorization, UUID client, UUID session,
                                                           boolean rathole) throws IOException {
        return subscribeCodex(id, authorization, client, session, rathole, null);
    }

    @Transactional
    @Override
    public RemoteCodexChannel.Subscription subscribeRathole(RemoteCodexChannel link, String authorization, UUID client,
                                                            UUID session) throws IOException {
        return subscribeCodex(link.runtimeId(), authorization, client, session, true, link);
    }

    private RemoteCodexChannel.Subscription subscribeCodex(String id, String authorization, UUID client, UUID session,
                                                            boolean rathole, RemoteCodexChannel expected) throws IOException {
        var runtime = authenticate(id, authorization, LockModeType.PESSIMISTIC_WRITE);
        requireCodex(runtime);
        var channel = rathole && hasAppServer(runtime) ? codexChannel.managed(runtime.tenantId, id) : codexChannel;
        boolean bound = rathole ? channel != null && channel.acceptsRathole(runtime.tenantId, id)
                : codexChannel.accepts(runtime.tenantId, id);
        if (!bound || expected != null && expected != channel) throw new AccessDeniedException("运行时未绑定 Codex 执行");
        var subscription = channel.subscribe(client, session);
        runtime.lastConnectedAt = Instant.now();
        return subscription;
    }

    private static void requireCodex(RuntimeConnection runtime) {
        if (runtime.maintenance || !"CODEX_APP_SERVER".equals(runtime.provider))
            throw new AccessDeniedException("运行时当前不接受 Codex 执行");
    }

    private void invalidateTransport(String runtimeId) {
        fileRequests.ifAvailable(requests -> requests.invalidate(runtimeId));
        if (codexChannel != null) codexChannel.invalidate(runtimeId);
    }

    private static FileRuntime fileRuntime(RuntimeConnection runtime) {
        return new FileRuntime(runtime.id, runtime.tenantId, runtime.tokenHash);
    }

    record FileRuntime(String id, String tenantId, String credentialHash) {
        @Override
        public String toString() {
            return "FileRuntime[id=" + id + "]";
        }
    }

    private RuntimeConnection owned(String tenant, String id) {
        return entities.createQuery("""
                from RuntimeConnection r where r.id = :id and r.tenantId = :tenant
                """, RuntimeConnection.class).setParameter("id", id).setParameter("tenant", tenant)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE).getResultList().stream()
                .filter(runtime -> tenant.equals(runtime.tenantId) && id.equals(runtime.id)).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "找不到运行时连接"));
    }

    private void requireWrite(String tenant, Authentication actor) {
        require(tenant, actor, "enterprise.agent-runtimes.write");
    }

    private void require(String tenant, Authentication actor, String... scopes) {
        if (!access.requirePreservingDenial(Domain.tenant(tenant), actor, "运行时管理权限不足", scopes))
            throw new AccessDeniedException("运行时管理权限不足");
    }

    private static String token() {
        byte[] secret = new byte[32];
        RANDOM.nextBytes(secret);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
    }

    private static String hash(String token) {
        return DigestUtils.sha256Hex(token.getBytes(StandardCharsets.US_ASCII));
    }

    private View viewForTransport(RuntimeConnection runtime, Instant now, String repositoryName) {
        if (codexChannel == null) return view(runtime, now, repositoryName);
        var online = codexChannel.connectionOnline(runtime.tenantId, runtime.id);
        if (online.isEmpty() && !hasAppServer(runtime)) return view(runtime, now, repositoryName);
        return view(runtime, online.orElse(false) ? "ONLINE" : runtime.lastConnectedAt == null ? "WAITING" : "OFFLINE",
                appServerForward(runtime), repositoryName);
    }

    static View view(RuntimeConnection runtime, Instant now) {
        return view(runtime, now, null);
    }

    private static View view(RuntimeConnection runtime, Instant now, String repositoryName) {
        String status = runtime.lastSeenAt == null ? "WAITING"
                : now.isBefore(runtime.lastSeenAt.plusSeconds(OFFLINE_SECONDS)) ? "ONLINE" : "OFFLINE";
        return view(runtime, status, null, repositoryName);
    }

    private static View view(RuntimeConnection runtime, String status, RatholeConnections.RuntimeForward forward,
                             String repositoryName) {
        boolean enabled = runtime.enabled && !runtime.maintenance;
        return new View(runtime.id, runtime.name, runtime.provider, enabled, enabled ? status : "DISABLED",
                runtime.lastConnectedAt, runtime.maxConcurrency,
                runtime.repositoryId, repositoryName, runtime.repositoryDirectory, runtime.localDirectory, runtime.appServerAddress, runtime.ratholePairId,
                forward == null ? runtime.appServerForwardId : forward.id(), forward == null ? null : "tcp://" + forward.address());
    }

    record View(String id, String name, String provider, boolean enabled, String status, Instant lastConnectedAt,
                int maxConcurrency,
                String repositoryId, String repositoryName, String repositoryDirectory, String localDirectory, String appServerAddress, String ratholePairId,
                String appServerForwardId, String appServerForwardAddress) {}
    record Credential(View runtime, String token) {}
}

@Entity
@Table(name = "summer_agent_runtime_connection", uniqueConstraints = @UniqueConstraint(columnNames = {"tenant_id", "name"}))
class RuntimeConnection {
    @Id @Column(name = "runtime_id", length = 36) String id;
    @Column(name = "tenant_id", nullable = false, length = 64) String tenantId;
    @Column(nullable = false, length = 120) String name;
    @Column(nullable = false, length = 32) String provider;
    @Column(nullable = false, length = 64) String tokenHash;
    @Column(nullable = false) boolean enabled;
    @Column(nullable = false) boolean maintenance;
    @Column(nullable = false) int maxConcurrency = 1;
    @Column(name = "directory_repository_id", length = 36, columnDefinition = "char(36)") String repositoryId;
    @Column(name = "repository_directory", length = 1024) String repositoryDirectory;
    @Column(name = "runtime_local_directory", length = 4096) String localDirectory;
    @Column(name = "local_directory_configured", nullable = false) boolean localDirectoryConfigured;
    @Column(nullable = false) Instant createdAt;
    Instant lastSeenAt;
    Instant lastConnectedAt;
    @Column(length = 128) String appServerAddress;
    @Column(length = 36) String ratholePairId;
    @Column(length = 36) String appServerForwardId;

    @Column(nullable = false) long accessVersion;

    @Embeddable
    record Member(@Column(name = "tenant_id", nullable = false, length = 64) String tenantId,
                  @Column(nullable = false, length = 64) String memberId) {}
    @Embeddable
    record Group(@Column(name = "tenant_id", nullable = false, length = 64) String tenantId,
                 @Column(nullable = false, length = 64) String groupId) {}

    @ElementCollection
    @CollectionTable(name = "summer_agent_runtime_member", joinColumns = @JoinColumn(name = "runtime_id"))
    Set<Member> members = new HashSet<>();
    @ElementCollection
    @CollectionTable(name = "summer_agent_runtime_group", joinColumns = @JoinColumn(name = "runtime_id"))
    Set<Group> groups = new HashSet<>();

    protected RuntimeConnection() {}

    RuntimeConnection(String id, String tenantId, String name, String provider, String tokenHash, Instant now) {
        this.id = id;
        this.tenantId = tenantId;
        this.name = name;
        this.provider = provider;
        this.tokenHash = tokenHash;
        this.enabled = true;
        this.createdAt = now;
    }
}
