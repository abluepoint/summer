package com.abluepoint.summer.sample.development;

import com.abluepoint.summer.sample.storage.FileIoError;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.core.Authentication;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static com.abluepoint.summer.sample.development.LocalProjectFilesConfiguration.Grant;

final class LocalRuntimeProjectFiles extends RuntimeProjectFileOperations {
    private static final int MAX_REPLY = 8 * 1024 * 1024;
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final AuthenticationTrustResolverImpl TRUST = new AuthenticationTrustResolverImpl();

    private final UUID runtimeId;
    private final Path python;
    private final Map<ProjectRef, Grant> grants;
    private final String script;

    LocalRuntimeProjectFiles(UUID runtimeId, Path python, List<Grant> grants) {
        this.runtimeId = Objects.requireNonNull(runtimeId, "Local file runtime ID is required");
        if (python == null || !python.isAbsolute()) throw new IllegalArgumentException("Configure an absolute Python executable");
        this.python = python.normalize();
        this.grants = Objects.requireNonNull(grants).stream().map(LocalRuntimeProjectFiles::checkedGrant)
                .collect(Collectors.toUnmodifiableMap(grant -> new ProjectRef(grant.enterpriseId(), runtimeId,
                        grant.projectId()), Function.identity()));
        List<Path> roots = this.grants.values().stream().map(grant -> grant.root().normalize()).toList();
        for (int first = 0; first < roots.size(); first++) {
            for (int second = first + 1; second < roots.size(); second++) {
                if (roots.get(first).startsWith(roots.get(second)) || roots.get(second).startsWith(roots.get(first))) {
                    throw new IllegalArgumentException("Local project file grants may not overlap");
                }
            }
        }
        script = workerScript();
    }

    static String workerScript() {
        try (var resource = LocalRuntimeProjectFiles.class.getResourceAsStream("/development/local_project.py")) {
            if (resource == null) throw new IllegalStateException("Project file runtime resource is missing");
            return new String(resource.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException unavailable) {
            throw new IllegalStateException("Project file runtime resource is unavailable", unavailable);
        }
    }

    private Grant authorized(ProjectRef project, Authentication actor, boolean write) throws IOException {
        if (project == null || project.projectId() == null || project.enterpriseId() == null
                || project.runtimeId() == null || !TRUST.isAuthenticated(actor)) {
            throw new AccessDeniedException("项目文件权限不足");
        }
        if (!runtimeId.equals(project.runtimeId())) {
            throw ReturnCode.RUNTIME_UNAVAILABLE.failure("文件运行时未连接");
        }
        Grant grant = grants.get(project);
        if (grant == null || !(grant.writers().contains(actor.getName()) || !write && grant.readers().contains(actor.getName()))) {
            throw new AccessDeniedException("项目文件权限不足");
        }
        return grant;
    }

    private static Grant checkedGrant(Grant grant) {
        if (grant.enterpriseId() == null || grant.enterpriseId().isBlank() || grant.projectId() == null
                || grant.root() == null || !grant.root().isAbsolute() || grant.root().getNameCount() == 0) {
            throw new IllegalArgumentException("Invalid local project file grant");
        }
        return new Grant(grant.enterpriseId(), grant.projectId(), grant.root(),
                grant.readers() == null ? Set.of() : Set.copyOf(grant.readers()),
                grant.writers() == null ? Set.of() : Set.copyOf(grant.writers()));
    }

    @Override
    protected JsonNode exchange(ProjectRef project, Authentication actor, String operation, List<String> path,
                                Map<String, ?> args) throws IOException {
        Grant grant = authorized(project, actor, "create".equals(operation) || "add".equals(operation));
        byte[] frame = JSON.writeValueAsBytes(Map.of("operation", operation, "root", grant.root().toString(),
                "enterprise", project.enterpriseId(), "runtime", project.runtimeId(), "project", project.projectId(),
                "path", path, "args", args));
        Process worker;
        try {
            worker = new ProcessBuilder(python.toString(), "-I", "-u", "-c", script)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        } catch (IOException unavailable) {
            throw ReturnCode.RUNTIME_UNAVAILABLE.failure("无法启动本机文件运行时");
        }
        var task = new FutureTask<>(() -> {
            try (var input = worker.getOutputStream()) {
                input.write(frame);
                input.write('\n');
            }
            try (var output = worker.getInputStream()) {
                byte[] reply = output.readNBytes(MAX_REPLY + 1);
                if (reply.length == 0 || reply.length > MAX_REPLY) {
                    throw ReturnCode.RUNTIME_UNAVAILABLE.failure("文件运行时响应不可用");
                }
                return JSON.readTree(reply);
            }
        });
        Thread.startVirtualThread(task);
        try {
            JsonNode reply = task.get(30, TimeUnit.SECONDS);
            if (reply.has("error")) {
                throw ReturnCode.valueOf(reply.path("error").asString()).failure(reply.path("message").asString());
            }
            return reply.required("value");
        } catch (TimeoutException failed) {
            throw ReturnCode.RUNTIME_UNAVAILABLE.failure("文件运行时超时，请核对文件状态后再试");
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw ReturnCode.RUNTIME_UNAVAILABLE.failure("文件运行时调用中断");
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof IOException known && FileIoError.reason(known) instanceof ReturnCode) throw known;
            throw ReturnCode.RUNTIME_UNAVAILABLE.failure("文件运行时响应不可用");
        } finally {
            if (worker.isAlive()) worker.toHandle().destroyForcibly();
            task.cancel(true);
        }
    }

}
