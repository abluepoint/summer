package com.abluepoint.summer.sample.development;

import com.abluepoint.summer.sample.storage.FileIoError;
import com.abluepoint.summer.sample.numbering.BusinessNumbers;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.support.TransactionTemplate;
import com.abluepoint.summer.sample.development.AgentExecutionSessions.Owner;
import com.abluepoint.summer.sample.resource.BusinessResourceAccess;
import com.abluepoint.summer.sample.storage.FileStorageService;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import jakarta.persistence.*;
import java.io.IOException;
import java.nio.file.*;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

@Service
@Transactional(readOnly = true)
class ExecutionProjects {
    record Project(UUID id, String name, UUID runtimeId, String localDirectory, String repositoryId,
                   String repositoryDirectory, long version, UUID codexProjectId, String businessCode) {
        Project(UUID id, String name, UUID runtimeId, String localDirectory, String repositoryId,
                String repositoryDirectory, long version, UUID codexProjectId) {
            this(id, name, runtimeId, localDirectory, repositoryId, repositoryDirectory, version, codexProjectId, null);
        }
        Project(UUID id, String name, UUID runtimeId, String localDirectory, String repositoryId, String repositoryDirectory, long version) {
            this(id, name, runtimeId, localDirectory, repositoryId, repositoryDirectory, version, null);
        }
    }
    record Settings(String name, UUID runtimeId, String localDirectory, String repositoryId,
                    String repositoryDirectory, long version) {}

    private final EntityManager entities;
    private final ExecutionRuntimeDirectory runtimes;
    private final RemoteCodexChannel remote;
    private final BusinessResourceAccess access;
    private final FileStorageService files;
    private final BusinessNumbers numbers;
    private final TransactionTemplate writes;

    ExecutionProjects(EntityManager entities, ExecutionRuntimeDirectory runtimes, RemoteCodexChannel remote, BusinessResourceAccess access,
                      FileStorageService files, BusinessNumbers numbers, PlatformTransactionManager transactions) {
        this.numbers = numbers;
        this.writes = new TransactionTemplate(transactions);
        this.entities = entities;
        this.runtimes = runtimes;
        this.remote = remote;
        this.access = access;
        this.files = files;
    }

    List<Project> list(Owner owner) {
        var allowed = runtimes.authorized(owner.enterprise(), owner.subject());
        return entities.createQuery("""
                from ExecutionProject p where p.enterprise = :enterprise and p.subject = :subject order by p.name, p.id
                """, ExecutionProject.class).setParameter("enterprise", owner.enterprise())
                .setParameter("subject", owner.subject()).getResultList().stream()
                .filter(p -> p.belongsTo(owner)).map(ExecutionProject::view)
                .filter(p -> allowed.contains(p.runtimeId())).toList();
    }

    Project get(Owner owner, UUID id) {
        var project = owned(owner, id, LockModeType.NONE).view();
        if (!runtimes.authorized(owner.enterprise(), owner.subject()).contains(project.runtimeId()))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "未获该运行时的使用授权");
        return project;
    }

    private ExecutionProject owned(Owner owner, UUID id, LockModeType lock) {
        var row = entities.find(ExecutionProject.class, id.toString(), lock);
        if (row == null || !row.belongsTo(owner)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "项目不存在");
        return row;
    }

    private ExecutionRuntimeDirectory.Option runtime(Owner owner, UUID id) {
        if (runtimes.configured() && !runtimes.authorized(owner.enterprise(), owner.subject()).contains(id))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "未获该运行时的使用授权");
        return runtimes.choices(owner.enterprise(), owner.subject()).stream().filter(r -> r.id().equals(id))
                .findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "项目运行时当前不可用"));
    }

    static Path directory(ExecutionRuntimeDirectory.Option runtime, String value) {
        var path = projectPath(runtime, value);
        try {
            if (path.equals(path.toRealPath()) && Files.isDirectory(path) && Files.isReadable(path)) return path;
        } catch (IOException ignored) {
            // Use the same response for inaccessible and out-of-scope paths.
        }
        throw invalidDirectory();
    }

    List<String> folders(Owner owner, UUID runtimeId, String localDirectory) {
        var runtime = runtime(owner, runtimeId);
        if (remote.configured()) return remoteFolders(runtime, projectPath(runtime, localDirectory), true);
        var path = directory(runtime, localDirectory);
        // The worker anchors each directory lookup to an open parent even on macOS.
        try {
            var worker = new ProcessBuilder("python3", "-I", "-c", LocalRuntimeProjectFiles.workerScript(),
                    "--list-folders", path.toString()).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            try (var output = worker.getInputStream()) {
                return List.of(JsonMapper.builder().build().readValue(output, String[].class));
            } finally {
                worker.destroy();
            }
        } catch (IOException unavailable) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "无法浏览所选运行时文件夹");
        }
    }

    private static Path projectPath(ExecutionRuntimeDirectory.Option runtime, String value) {
        try {
            Path root = Path.of(runtime.workspace());
            Path path = Path.of(value);
            if (path.isAbsolute() && path.startsWith(root) && path.equals(path.normalize())) {
                for (var segment : root.relativize(path))
                    if (segment.toString().startsWith(".")) throw new InvalidPathException(value, "隐藏目录");
                return path;
            }
        } catch (InvalidPathException ignored) {
            // Use the same response for inaccessible and out-of-scope paths.
        }
        throw invalidDirectory();
    }

    private static ResponseStatusException invalidDirectory() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择该运行时工作目录内可访问的真实文件夹");
    }

    private List<String> remoteFolders(ExecutionRuntimeDirectory.Option runtime, Path path, boolean listChildren) {
        try (var rpc = CodexQueries.connectorQuery(remote.forExecution(runtime.id())::open, Duration.ofSeconds(5))) {
            var result = rpc.call("summer/projectFolders", Map.of("root", runtime.workspace(), "path", path.toString(),
                    "listChildren", listChildren));
            if (!result.path("valid").asBoolean()) throw invalidDirectory();
            return result.path("folders").valueStream().map(node -> node.asString()).toList();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException | IllegalArgumentException unavailable) {
            // The runtime can disconnect after it was selected.
        }
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "暂时无法读取运行时文件夹，请确认运行时在线后重试");
    }

    private Path validateDirectory(ExecutionRuntimeDirectory.Option runtime, String value) {
        if (!remote.configured()) return directory(runtime, value);
        var path = projectPath(runtime, value);
        remoteFolders(runtime, path, false);
        return path;
    }

    @Transactional(propagation = Propagation.NEVER)
    Project save(Owner owner, UUID id, Settings input, Authentication actor) {
        return save(owner, id, input, actor, null);
    }

    record ImportMapping(UUID runtimeId, String localDirectory, String repositoryId, String repositoryDirectory) {}

    @Transactional(propagation = Propagation.NEVER)
    Project importProject(Owner owner, CodexDesktopHistory.Source source, ImportMapping mapping, Authentication actor) {
        if (!source.roots().contains(mapping.localDirectory()))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Codex 项目目录已变更，请重新选择");
        var existing = list(owner);
        for (var project : existing) if (source.id().equals(project.codexProjectId())) return project;
        // Reuse a matching manual project so its existing Summer sessions keep their parent.
        var matches = existing.stream().filter(p -> p.codexProjectId() == null && p.runtimeId().equals(mapping.runtimeId())
                && p.localDirectory().equals(mapping.localDirectory())).toList();
        var match = matches.size() == 1 ? matches.getFirst() : matches.stream()
                .filter(p -> p.name().equals(source.name())).findFirst().orElse(null);
        String name = match == null ? source.name().strip() : match.name();
        if (name.isEmpty() || name.length() > 120) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请在 Codex 中设置 1 至 120 字的项目名称");
        UUID id = match == null ? UUID.nameUUIDFromBytes((owner.enterprise() + "\0" + owner.subject() + "\0" + source.id())
                .getBytes(java.nio.charset.StandardCharsets.UTF_8)) : match.id();
        return save(owner, id, new Settings(name, mapping.runtimeId(), mapping.localDirectory(),
                mapping.repositoryId(), mapping.repositoryDirectory(), match == null ? 0 : match.version()), actor, source.id());
    }

    private Project save(Owner owner, UUID id, Settings input, Authentication actor, UUID source) {
        var runtime = runtime(owner, input.runtimeId());
        var row = entities.find(ExecutionProject.class, id.toString());
        if (row != null && !row.belongsTo(owner)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "项目不存在");
        if (row != null && row.codexProjectId != null) {
            if (source != null && source.toString().equals(row.codexProjectId)) return row.view();
            if (source != null || !row.runtimeId.equals(runtime.id().toString()) || !row.localDirectory.equals(input.localDirectory()))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "导入项目的本机目录与 Codex 绑定");
        }
        var local = source == null && (row == null || row.codexProjectId == null)
                ? validateDirectory(runtime, input.localDirectory()) : Path.of(input.localDirectory());
        String folder = input.repositoryDirectory();
        boolean runtimeMapping = input.repositoryId().equals(runtime.repositoryId())
                && folder.equals(runtime.repositoryDirectory());
        if (!runtimeMapping && !access.requireHttp(Domain.platform(), actor, "GET",
                "/api/v1/platform/file-storage-policies/repositories/{id}/folders", "platform.capabilities.read"))
            throw new AccessDeniedException("文件存储库目录权限不足");
        try {
            files.repository(input.repositoryId()).list(folder);
        } catch (IOException failure) {
            if (!(FileIoError.reason(failure) instanceof FileStorageService.ReturnCode code)) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "存储库暂不可用");
            }
            throw new ResponseStatusException(switch (code) {
                case INVALID_REQUEST -> HttpStatus.BAD_REQUEST;
                case NOT_FOUND -> HttpStatus.NOT_FOUND;
                case REFUSED -> HttpStatus.FORBIDDEN;
                default -> HttpStatus.SERVICE_UNAVAILABLE;
            }, "无法使用所选存储库目录");
        }
        if (input.version() == 0 && row == null) {
            return numbers.project(Domain.enterprise(owner.enterprise()), id.toString(),
                    claim -> persist(owner, id, input, source, local, claim));
        }
        return writes.execute(ignored -> persist(owner, id, input, source, local, null));
    }

    private Project persist(Owner owner, UUID id, Settings input, UUID source, Path local,
                            java.util.function.Supplier<BusinessNumbers.Assignment> claim) {
        var row = entities.find(ExecutionProject.class, id.toString(), LockModeType.PESSIMISTIC_WRITE);
        if (row != null && !row.belongsTo(owner)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "项目不存在");
        if (row != null && row.codexProjectId != null) {
            if (source != null && source.toString().equals(row.codexProjectId)) return row.view();
            if (source != null || !row.runtimeId.equals(input.runtimeId().toString()) || !row.localDirectory.equals(input.localDirectory()))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "导入项目的本机目录与 Codex 绑定");
        }
        String folder = input.repositoryDirectory();
        if (row == null) {
            if (input.version() != 0 || claim == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "项目已移除");
            row = new ExecutionProject();
            row.id = id.toString();
            row.businessCode = claim.get().businessCode();
            row.enterprise = owner.enterprise();
            row.subject = owner.subject();
        }
        // A client retry after a lost create response retains the original project ID.
        if (input.version() == 0 && row.revision == 1 && row.name.equals(input.name().strip())
                && row.runtimeId.equals(input.runtimeId().toString()) && row.localDirectory.equals(local.toString())
                && row.repositoryId.equals(input.repositoryId()) && row.repositoryDirectory.equals(folder)) return row.view();
        checkVersion(row, input.version());
        row.name = input.name().strip();
        row.runtimeId = input.runtimeId().toString();
        row.localDirectory = local.toString();
        row.repositoryId = input.repositoryId();
        row.repositoryDirectory = folder;
        if (source != null) row.codexProjectId = source.toString();
        row.revision++;
        if (input.version() == 0) entities.persist(row);
        try {
            entities.flush();
        } catch (org.hibernate.exception.ConstraintViolationException conflict) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "项目名称或标识已使用");
        }
        return row.view();
    }

    @Transactional
    void remove(Owner owner, UUID id, long version) {
        var row = owned(owner, id, LockModeType.PESSIMISTIC_WRITE);
        checkVersion(row, version);
        entities.remove(row);
    }

    private static void checkVersion(ExecutionProject row, long version) {
        if (row.revision != version) throw new ResponseStatusException(HttpStatus.CONFLICT, "项目已变更，请刷新后重试");
    }
}

@Entity
@Table(name = "summer_execution_project", uniqueConstraints = {
        @UniqueConstraint(columnNames = {"enterprise", "subject", "name"}),
        @UniqueConstraint(columnNames = {"enterprise", "business_code"})})
class ExecutionProject {
    @Id @Column(length = 36) String id;
    @Column(nullable = false, length = 64) String enterprise;
    @Column(nullable = false, length = 128) String subject;
    @Column(nullable = false, length = 120) String name;
    @Column(nullable = false, length = 36) String runtimeId;
    @Column(nullable = false, length = 4096) String localDirectory;
    @Column(nullable = false, length = 36) String repositoryId;
    @Column(nullable = false, length = 1024) String repositoryDirectory;
    @Column(length = 36) String codexProjectId;
    @Column(name = "business_code", length = 48, updatable = false) String businessCode;
    @Column(nullable = false) long revision;

    boolean belongsTo(Owner owner) { return enterprise.equals(owner.enterprise()) && subject.equals(owner.subject()); }
    ExecutionProjects.Project view() {
        return new ExecutionProjects.Project(UUID.fromString(id), name, UUID.fromString(runtimeId), localDirectory,
                repositoryId, repositoryDirectory, revision, codexProjectId == null ? null : UUID.fromString(codexProjectId), businessCode);
    }
}
