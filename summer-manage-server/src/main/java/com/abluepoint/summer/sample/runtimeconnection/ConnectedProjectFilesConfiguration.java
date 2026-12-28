package com.abluepoint.summer.sample.runtimeconnection;

import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import com.abluepoint.summer.sample.authorization.application.permission.ManagedConsumerAccess;
import com.abluepoint.summer.sample.development.ProjectFiles;
import com.abluepoint.summer.sample.development.RemoteCodexChannel;
import com.abluepoint.summer.sample.development.RuntimeProjectFileOperations;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
class ConnectedProjectFilesConfiguration {
    @Bean
    RuntimeFileRequests runtimeFileRequests() {
        return new RuntimeFileRequests(Duration.ofSeconds(2), Duration.ofSeconds(30));
    }

    @Bean
    @Primary
    ProjectFiles connectedProjectFiles(RuntimeFileRequests requests, ManagedConsumerAccess access,
                                       CloudProjectFiles cloud, ProjectFileGrants grants, RuntimeAccess runtimeAccess,
                                       RemoteCodexChannel channel) {
        return new ConnectedProjectFiles(requests, access, cloud, grants, runtimeAccess, channel);
    }

    private static final class ConnectedProjectFiles extends RuntimeProjectFileOperations {
        private static final JsonMapper JSON = JsonMapper.builder().build();
        private static final AuthenticationTrustResolverImpl TRUST = new AuthenticationTrustResolverImpl();
        private final RuntimeFileRequests requests;
        private final ManagedConsumerAccess access;
        private final CloudProjectFiles cloud;
        private final ProjectFileGrants grants;
        private final RuntimeAccess runtimeAccess;
        private final RemoteCodexChannel channel;

        private ConnectedProjectFiles(RuntimeFileRequests requests, ManagedConsumerAccess access,
                                      CloudProjectFiles cloud, ProjectFileGrants grants, RuntimeAccess runtimeAccess,
                                      RemoteCodexChannel channel) {
            this.requests = requests;
            this.access = access;
            this.cloud = cloud;
            this.grants = grants;
            this.runtimeAccess = runtimeAccess;
            this.channel = channel;
        }

        @Override
        protected JsonNode exchange(ProjectRef project, Authentication actor, String operation,
                                    List<String> path, Map<String, ?> args) throws IOException {
            if (project == null || project.tenantId() == null || project.projectId() == null
                    || project.runtimeId() == null || !TRUST.isAuthenticated(actor)) {
                throw new AccessDeniedException("项目文件权限不足");
            }
            boolean write = "create".equals(operation) || "add".equals(operation);
            var runtime = requireRuntime(project, actor);
            var route = grants.route(project);
            if (route != null) {
                requireRuntimeScope(actor, write);
                route.require(actor.getName(), write);
                JsonNode result = cloud.execute(project, route.repositoryId(), operation, path, args);
                if (!runtime.equals(requireRuntime(project, actor))) throw new AccessDeniedException("运行时凭据已变更");
                var current = grants.route(project);
                if (current == null || !route.repositoryId().equals(current.repositoryId())) {
                    throw new AccessDeniedException("项目文件权限不足");
                }
                current.require(actor.getName(), write);
                return result;
            }
            // Never downgrade an explicit cloud grant on the original ID after an import.
            checkSourceGrant(project);
            // The project controller already authorized the current operation and resolved its owner.
            // A desktop user need not also administer runtime connections.
            if (!ManagedConsumerAccess.delegated(actor, "enterprise.agent-execution.run"))
                requireRuntimeScope(actor, write);
            var direct = channel.projectFiles(project, runtime.credentialHash(), operation, path, args);
            if (direct.isEmpty()) {
                // A legacy agent can serve files independently of the execution bridge.
                // Keep the first-poll handoff for runtimes with no bridge configured.
                var online = channel.connectionOnline(project.tenantId(), runtime.id());
                if (online.isPresent() && !requests.hasPoller(runtime)) {
                    throw ReturnCode.RUNTIME_UNAVAILABLE.failure(online.get()
                            ? "当前运行时未提供项目文件访问，请在 Summer Client 对应连接的「项目与权限」中开启「提供项目文件访问」，保存并应用"
                            : "当前运行时离线，请在 Summer Client 中连接该运行时后刷新");
                }
                requireRuntimeScope(actor, write);
            }
            try {
                JsonNode reply = direct.isPresent() ? direct.get()
                        : legacyRequest(runtime, project, actor, operation, path, args);
                if (reply == null || !reply.isObject()) throw new IllegalArgumentException("Invalid file reply");
                if (reply.has("error")) {
                    String code = reply.path("error").asString();
                    if ("ACCESS_DENIED".equals(code)) throw new AccessDeniedException("项目文件权限不足");
                    throw ReturnCode.valueOf(code).failure("文件运行时拒绝或未完成本次操作");
                }
                if (!runtime.equals(requireRuntime(project, actor))) throw new AccessDeniedException("运行时凭据已变更");
                if (grants.route(project) != null) throw new AccessDeniedException("项目文件权限不足");
                checkSourceGrant(project);
                return reply.required("value");
            } catch (JacksonException | IllegalArgumentException invalid) {
                throw ReturnCode.RUNTIME_UNAVAILABLE.failure("文件运行时响应无效");
            }
        }

        private static void requireRuntimeScope(Authentication actor, boolean write) {
            String writeScope = "enterprise.agent-runtimes.write";
            if (!(write ? ManagedConsumerAccess.delegated(actor, writeScope)
                    : ManagedConsumerAccess.delegated(actor, "enterprise.agent-runtimes.read", writeScope)))
                throw new AccessDeniedException("项目文件权限不足");
        }

        private JsonNode legacyRequest(RuntimeConnectionService.FileRuntime runtime, ProjectRef project,
                                       Authentication actor, String operation, List<String> path, Map<String, ?> args)
                throws IOException {
            var fileArgs = new java.util.HashMap<String, Object>(args);
            if (project.codex() != null) fileArgs.put("codex", project.codex());
            byte[] command = JSON.writeValueAsBytes(Map.of(
                    "operation", operation, "enterprise", project.tenantId(), "runtime", project.runtimeId(),
                    "project", project.projectId(), "actor", actor.getName(), "path", path, "args", fileArgs));
            return JSON.readTree(requests.exchange(runtime, command));
        }

        private void checkSourceGrant(ProjectRef project) {
            var sourceId = project.workspace() != null ? project.workspace().sourceId()
                    : project.codex() == null ? null : project.codex().id();
            if (sourceId != null && !sourceId.equals(project.projectId())
                    && grants.route(new ProjectRef(project.tenantId(), project.runtimeId(), sourceId)) != null)
                throw new AccessDeniedException("项目文件权限不足");
        }

        private RuntimeConnectionService.FileRuntime requireRuntime(ProjectRef project, Authentication actor) {
            if (actor instanceof JwtAuthenticationToken jwt) {
                Instant expires = jwt.getToken().getExpiresAt();
                if (expires == null || !expires.isAfter(Instant.now())) {
                    throw new AccessDeniedException("项目文件权限不足");
                }
            }
            if (!access.managed(Domain.tenant(project.tenantId()))) throw new AccessDeniedException("项目文件权限不足");
            return runtimeAccess.fileRuntime(project.tenantId(), actor.getName(), project.runtimeId());
        }
    }
}
