package com.abluepoint.summer.sample.runtimeconnection;

import com.abluepoint.summer.sample.authorization.AuthorizationService;
import com.abluepoint.summer.sample.authorization.application.permission.ManagedConsumerAccess;
import com.abluepoint.summer.sample.development.ProjectFiles;
import com.abluepoint.summer.sample.development.RuntimeProjectFileOperations;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
class ConnectedProjectFilesConfiguration {
    @Bean
    RuntimeFileRequests runtimeFileRequests(StringRedisTemplate redis) {
        return new RuntimeFileRequests(redis, Duration.ofSeconds(35));
    }

    @Bean
    @Primary
    ProjectFiles connectedProjectFiles(RuntimeConnectionService connections, RuntimeFileRequests requests,
                                       AuthorizationService authorization, PlatformTransactionManager transactions,
                                       CloudProjectFiles cloud, ProjectFileGrants grants, RuntimeAccess runtimeAccess) {
        var membershipTransaction = new TransactionTemplate(transactions);
        membershipTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        membershipTransaction.setReadOnly(true);
        return new ConnectedProjectFiles(connections, requests, authorization, membershipTransaction,
                cloud, grants, runtimeAccess);
    }

    private static final class ConnectedProjectFiles extends RuntimeProjectFileOperations {
        private static final JsonMapper JSON = JsonMapper.builder().build();
        private static final AuthenticationTrustResolverImpl TRUST = new AuthenticationTrustResolverImpl();
        private final RuntimeConnectionService connections;
        private final RuntimeFileRequests requests;
        private final AuthorizationService authorization;
        private final TransactionTemplate membershipTransaction;
        private final CloudProjectFiles cloud;
        private final ProjectFileGrants grants;
        private final RuntimeAccess runtimeAccess;

        private ConnectedProjectFiles(RuntimeConnectionService connections, RuntimeFileRequests requests,
                                      AuthorizationService authorization, TransactionTemplate membershipTransaction,
                                      CloudProjectFiles cloud, ProjectFileGrants grants, RuntimeAccess runtimeAccess) {
            this.connections = connections;
            this.requests = requests;
            this.authorization = authorization;
            this.membershipTransaction = membershipTransaction;
            this.cloud = cloud;
            this.grants = grants;
            this.runtimeAccess = runtimeAccess;
        }

        @Override
        protected JsonNode exchange(ProjectRef project, Authentication actor, String operation,
                                    List<String> path, Map<String, ?> args) throws IOException {
            if (project == null || project.tenantId() == null || project.projectId() == null
                    || project.runtimeId() == null || !TRUST.isAuthenticated(actor)) {
                throw new AccessDeniedException("项目文件权限不足");
            }
            boolean write = "create".equals(operation) || "add".equals(operation);
            String writeScope = "enterprise.agent-runtimes.write";
            if (!(write ? ManagedConsumerAccess.delegated(actor, writeScope)
                    : ManagedConsumerAccess.delegated(actor, "enterprise.agent-runtimes.read", writeScope))) {
                throw new AccessDeniedException("项目文件权限不足");
            }
            requireMembership(project, actor);
            var route = grants.route(project);
            if (route != null) {
                route.require(actor.getName(), write);
                connections.verifyProjectFileRuntime(project);
                JsonNode result = cloud.execute(project, route.repositoryId(), operation, path, args);
                requireMembership(project, actor);
                var current = grants.route(project);
                if (current == null || !route.repositoryId().equals(current.repositoryId())) {
                    throw new AccessDeniedException("项目文件权限不足");
                }
                current.require(actor.getName(), write);
                return result;
            }
            // Never downgrade an explicit cloud grant on the original ID after an import.
            checkSourceGrant(project);
            var fileArgs = new java.util.HashMap<String, Object>(args);
            if (project.codex() != null) fileArgs.put("codex", project.codex());
            byte[] command = JSON.writeValueAsBytes(Map.of(
                    "operation", operation, "enterprise", project.tenantId(), "runtime", project.runtimeId(),
                    "project", project.projectId(), "actor", actor.getName(), "path", path, "args", fileArgs));
            byte[] response = requests.await(connections.enqueueProjectFiles(project, command));
            try {
                JsonNode reply = JSON.readTree(response);
                if (reply == null || !reply.isObject()) throw new IllegalArgumentException("Invalid file reply");
                if (reply.has("error")) {
                    String code = reply.path("error").asString();
                    if ("ACCESS_DENIED".equals(code)) throw new AccessDeniedException("项目文件权限不足");
                    throw ReturnCode.valueOf(code).failure("文件运行时拒绝或未完成本次操作");
                }
                requireMembership(project, actor);
                if (grants.route(project) != null) throw new AccessDeniedException("项目文件权限不足");
                checkSourceGrant(project);
                return reply.required("value");
            } catch (JacksonException | IllegalArgumentException invalid) {
                throw ReturnCode.RUNTIME_UNAVAILABLE.failure("文件运行时响应无效");
            }
        }

        private void checkSourceGrant(ProjectRef project) {
            var source = project.codex();
            if (source != null && !source.id().equals(project.projectId())
                    && grants.route(new ProjectRef(project.tenantId(), project.runtimeId(), source.id())) != null)
                throw new AccessDeniedException("项目文件权限不足");
        }

        private void requireMembership(ProjectRef project, Authentication actor) {
            if (actor instanceof JwtAuthenticationToken jwt) {
                Instant expires = jwt.getToken().getExpiresAt();
                if (expires == null || !expires.isAfter(Instant.now())) {
                    throw new AccessDeniedException("项目文件权限不足");
                }
            }
            membershipTransaction.executeWithoutResult(status -> {
                authorization.requireEnterpriseMembership(project.tenantId(), actor);
                if (!runtimeAccess.authorized(project.tenantId(), actor.getName()).contains(project.runtimeId()))
                    throw new AccessDeniedException("未获该运行时的使用授权");
            });
        }
    }
}
