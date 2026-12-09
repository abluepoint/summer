package com.abluepoint.summer.sample.runtimeconnection;

import com.abluepoint.summer.sample.storage.FileIoError;
import com.abluepoint.summer.sample.development.ProjectFiles;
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
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

@Service
@Transactional(readOnly = true)
public class RuntimeConnectionService {
    static final long CHECK_IN_SECONDS = 30;
    private static final long OFFLINE_SECONDS = 90;
    private static final SecureRandom RANDOM = new SecureRandom();
    private final EntityManager entities;
    private final BusinessResourceAccess access;
    private static final String REPOSITORY_FOLDERS = "/api/v1/platform/file-storage-policies/repositories/{id}/folders";
    private final ObjectProvider<RuntimeFileRequests> fileRequests;
    private final FileStorageService storage;
    @org.springframework.beans.factory.annotation.Autowired
    private com.abluepoint.summer.sample.development.RemoteCodexChannel codexChannel;

    RuntimeConnectionService(EntityManager entities, BusinessResourceAccess access,
                             ObjectProvider<RuntimeFileRequests> fileRequests, FileStorageService storage) {
        this.entities = entities;
        this.access = access;
        this.fileRequests = fileRequests;
        this.storage = storage;
    }

    List<View> list(String tenant, Authentication actor) {
        require(tenant, actor, "enterprise.agent-runtimes.read", "enterprise.agent-runtimes.write");
        Instant now = Instant.now();
        return entities.createQuery("""
                from RuntimeConnection r where r.enterpriseId = :tenant order by r.createdAt desc, r.id
                """, RuntimeConnection.class).setParameter("tenant", tenant).getResultList().stream()
                .map(runtime -> viewForTransport(runtime, now)).toList();
    }

    @Transactional
    Credential create(String tenant, String name, String provider, Integer maxConcurrency, Authentication actor) {
        requireWrite(tenant, actor);
        String token = token();
        var runtime = new RuntimeConnection(UUID.randomUUID().toString(), tenant, name.strip(), provider, hash(token), Instant.now());
        if (maxConcurrency != null) runtime.maxConcurrency = maxConcurrency;
        try {
            entities.persist(runtime);
            entities.flush();
        } catch (org.hibernate.exception.ConstraintViolationException | DataIntegrityViolationException conflict) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "当前企业已有同名运行时");
        }
        return new Credential(view(runtime, Instant.now()), token);
    }

    @Transactional
    View update(String tenant, String id, RuntimeConnectionController.Status input, Authentication actor) {
        requireWrite(tenant, actor);
        var runtime = owned(tenant, id);
        boolean mapping = input.repositoryId() != null || input.repositoryDirectory() != null;
        boolean clearMapping = Boolean.TRUE.equals(input.clearDirectoryMapping());
        boolean clearLocal = Boolean.TRUE.equals(input.clearLocalDirectory());
        if (clearLocal && input.localDirectory() != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不能同时填写和清空运行时本机目录");
        }
        if (mapping && (clearMapping || input.repositoryId() == null || input.repositoryDirectory() == null)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择文件存储库及目录");
        }
        if (input.name() == null && input.enabled() == null && input.maintenance() == null
                && input.maxConcurrency() == null && !mapping && !clearMapping && input.localDirectory() == null && !clearLocal) {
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
        return view(runtime, Instant.now());
    }

    private void requireRepositoryDirectory(String repositoryId, String folder, Authentication actor) {
        if (!access.requireHttp(Domain.platform(), actor, "GET", REPOSITORY_FOLDERS, "platform.capabilities.read")) {
            throw new AccessDeniedException("文件存储库目录权限不足");
        }
        try {
            storage.repository(repositoryId).list(folder);
        } catch (IOException failure) {
            if (!(FileIoError.reason(failure) instanceof FileStorageService.ErrorCode code)) {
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
                from ProjectFileGrant g where g.enterpriseId = :tenant and g.key.runtimeId = :runtime
                """, ProjectFileGrant.class)
                .setParameter("tenant", tenant).setParameter("runtime", runtime.id).getResultList();
        grants.forEach(entities::remove);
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
        return new Credential(view(runtime, Instant.now()), token);
    }

    @Transactional
    void checkIn(String id, String authorization, String localDirectory) {
        var runtime = authenticate(id, authorization, LockModeType.PESSIMISTIC_WRITE);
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
        if (runtime == null || !id.equals(runtime.id) || !project.enterpriseId().equals(runtime.enterpriseId)) {
            throw new AccessDeniedException("项目文件权限不足");
        }
        if (!runtime.enabled) {
            throw ProjectFiles.ErrorCode.RUNTIME_UNAVAILABLE.failure("文件运行时已停用");
        }
        if (runtime.maintenance) {
            throw ProjectFiles.ErrorCode.RUNTIME_UNAVAILABLE.failure("文件运行时正在维护");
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
        if (runtime.maintenance || !"CODEX_APP_SERVER".equals(runtime.provider))
            throw new AccessDeniedException("运行时当前不接受 Codex 执行");
        return runtime.enterpriseId;
    }

    private void invalidateTransport(String runtimeId) {
        fileRequests.ifAvailable(requests -> requests.invalidate(runtimeId));
        if (codexChannel != null) codexChannel.invalidate(runtimeId);
    }

    private static FileRuntime fileRuntime(RuntimeConnection runtime) {
        return new FileRuntime(runtime.id, runtime.enterpriseId, runtime.tokenHash);
    }

    record FileRuntime(String id, String enterpriseId, String credentialHash) {
        @Override
        public String toString() {
            return "FileRuntime[id=" + id + "]";
        }
    }

    private RuntimeConnection owned(String tenant, String id) {
        return entities.createQuery("""
                from RuntimeConnection r where r.id = :id and r.enterpriseId = :tenant
                """, RuntimeConnection.class).setParameter("id", id).setParameter("tenant", tenant)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE).getResultList().stream()
                .filter(runtime -> tenant.equals(runtime.enterpriseId) && id.equals(runtime.id)).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "找不到运行时连接"));
    }

    private void requireWrite(String tenant, Authentication actor) {
        require(tenant, actor, "enterprise.agent-runtimes.write");
    }

    private void require(String tenant, Authentication actor, String... scopes) {
        if (!access.requirePreservingDenial(Domain.enterprise(tenant), actor, "运行时管理权限不足", scopes))
            throw new AccessDeniedException("运行时管理权限不足");
    }

    private static String token() {
        byte[] secret = new byte[32];
        RANDOM.nextBytes(secret);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
    }

    private static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private View viewForTransport(RuntimeConnection runtime, Instant now) {
        var rathole = codexChannel.ratholeOnline(runtime.enterpriseId, runtime.id);
        if (rathole.isEmpty()) return view(runtime, now);
        return new View(runtime.id, runtime.name, runtime.provider, runtime.enabled,
                !runtime.enabled ? "DISABLED" : !runtime.maintenance && rathole.get() ? "ONLINE" : "OFFLINE",
                runtime.lastSeenAt, 0, runtime.maintenance, runtime.maxConcurrency,
                runtime.repositoryId, runtime.repositoryDirectory, runtime.localDirectory);
    }

    static View view(RuntimeConnection runtime, Instant now) {
        String status = !runtime.enabled ? "DISABLED"
                : runtime.lastSeenAt == null ? "WAITING"
                : now.isBefore(runtime.lastSeenAt.plusSeconds(OFFLINE_SECONDS)) ? "ONLINE" : "OFFLINE";
        return new View(runtime.id, runtime.name, runtime.provider, runtime.enabled, status, runtime.lastSeenAt,
                CHECK_IN_SECONDS, runtime.maintenance, runtime.maxConcurrency,
                runtime.repositoryId, runtime.repositoryDirectory, runtime.localDirectory);
    }

    record View(String id, String name, String provider, boolean enabled, String status, Instant lastSeenAt,
                long checkInSeconds, boolean maintenance, int maxConcurrency,
                String repositoryId, String repositoryDirectory, String localDirectory) {}
    record Credential(View runtime, String token) {}
}

@Entity
@Table(name = "summer_agent_runtime_connection", uniqueConstraints = @UniqueConstraint(columnNames = {"enterprise_id", "name"}))
class RuntimeConnection {
    @Id @Column(name = "runtime_id", length = 36) String id;
    @Column(nullable = false, length = 64) String enterpriseId;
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

    protected RuntimeConnection() {}

    RuntimeConnection(String id, String enterpriseId, String name, String provider, String tokenHash, Instant now) {
        this.id = id;
        this.enterpriseId = enterpriseId;
        this.name = name;
        this.provider = provider;
        this.tokenHash = tokenHash;
        this.enabled = true;
        this.createdAt = now;
    }
}
