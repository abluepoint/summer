package com.abluepoint.summer.sample.development;

import com.abluepoint.summer.common.error.ReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.mvc.error.MvcReturnCode;
import com.abluepoint.summer.sample.error.SampleTransportReturnCode;
import com.abluepoint.summer.sample.identity.AgentTaskNotifications;
import com.abluepoint.summer.common.response.ApiResponse;
import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.api.RawResponse;
import com.abluepoint.summer.mvc.request.RequestIdAccessor;
import com.abluepoint.summer.sample.resource.BusinessResourceAccess;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import com.abluepoint.summer.mvc.validate.FieldValues;
import org.springframework.web.multipart.MultipartFile;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.ContentDisposition;
import java.nio.charset.StandardCharsets;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.core.task.VirtualThreadTaskExecutor;
import org.springframework.web.context.request.async.WebAsyncTask;

@RestController
@RequestMapping("/api/v1/enterprises/{enterpriseId}/agent-executions")
@PreAuthorize("isAuthenticated()")
class AgentExecutionController {
    private final ExecutionProjects projects;
    private final AgentProjectLookup lookup;
    private final AgentTaskNotifications notifications;
    private final AgentExecutionProfiles profiles;
    private final BusinessResourceAccess access;
    private final RequestIdAccessor requestId;
    private final HttpServletRequest request;

    AgentExecutionController(ExecutionProjects projects, AgentExecutionProfiles profiles, BusinessResourceAccess access,
                             RequestIdAccessor requestId, HttpServletRequest request, AgentTaskNotifications notifications) {
        this.request = request;
        this.projects = projects;
        this.lookup = new AgentProjectLookup(profiles, projects);
        this.notifications = notifications;
        this.profiles = profiles;
        this.access = access;
        this.requestId = requestId;
    }

    @GetMapping @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    ResponseEntity<ApiResponse<AgentExecutionSessions.Index>> list(@PathVariable String enterpriseId, Authentication actor) {
        var owner = owner(enterpriseId, actor);
        var execution = profiles.forOwner(owner);
        return response(execution.list(owner, projects.list(owner)));
    }

    @GetMapping("/rate-limits") @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "runtimeId", required = false, style = "applicationIdStyle")
    ResponseEntity<ApiResponse<AgentRuntime.RateLimits>> rateLimits(@PathVariable String enterpriseId,
            @RequestParam(required = false) UUID runtimeId, Authentication actor) {
        var owner = owner(enterpriseId, actor);
        return response(profiles.forOwner(owner).rateLimits(owner, runtimeId));
    }

    @GetMapping("/runtimes/{runtimeId}/models") @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "runtimeId", style = "applicationIdStyle")
    ResponseEntity<ApiResponse<AgentRuntime.ModelCatalog>> nativeModels(@PathVariable String enterpriseId,
            @PathVariable UUID runtimeId, Authentication actor) {
        var owner = owner(enterpriseId, actor);
        return response(profiles.forOwner(owner).nativeModels(owner, runtimeId));
    }

    @GetMapping("/projects/codex") @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "runtimeId", required = false, style = "applicationIdStyle")
    ResponseEntity<ApiResponse<List<CodexDesktopHistory.Source>>> codexProjects(@PathVariable String enterpriseId, Authentication actor) {
        // Keep the handler signature used by existing interface grants.
        String selected = FieldValues.from(request).get("runtimeId", String.class);
        UUID runtimeId = selected == null ? null : UUID.fromString(selected);
        var owner = owner(enterpriseId, actor);
        return response(profiles.forOwner(owner).desktopHistory(owner, runtimeId).projects(true));
    }

    @PutMapping(value = "/projects/codex/{sourceId}", consumes = MediaType.APPLICATION_JSON_VALUE) @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "sourceId", style = "applicationIdStyle")
    @Field(param = "runtimeId", style = "applicationIdStyle")
    @Field(param = "localDirectory", style = "runtimeLocalDirectoryStyle")
    @Field(param = "repositoryId", style = "fileRepositoryIdStyle")
    @Field(param = "repositoryDirectory", style = "fileKeyStyle")
    ResponseEntity<ApiResponse<ExecutionProjects.Project>> importCodex(@PathVariable String enterpriseId, @PathVariable UUID sourceId,
            @RequestBody ExecutionProjects.ImportMapping mapping, Authentication actor) {
        var owner = owner(enterpriseId, actor);
        var source = profiles.forOwner(owner).desktopHistory(owner, mapping.runtimeId()).projects().stream().filter(p -> p.id().equals(sourceId))
                .findFirst().orElseThrow(() -> new ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND, "Codex 项目不存在"));
        return response(projects.importProject(owner, source, mapping, actor));
    }

    @GetMapping("/projects/{projectId}/sessions/{chatId}") @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "projectId", style = "applicationIdStyle")
    @Field(param = "chatId", style = "applicationIdStyle")
    @Field(param = "stepsTurnId", required = false, style = "applicationIdStyle")
    @Field(param = "commandPreviews", required = false, style = "booleanStyle")
    @Field(param = "commandStepId", required = false, style = "agentCommandStepIdStyle")
    ResponseEntity<ApiResponse<AgentExecutionSessions.Detail>> codexSession(@PathVariable String enterpriseId, @PathVariable UUID projectId,
            @PathVariable UUID chatId, @RequestParam(required = false) UUID stepsTurnId, Authentication actor) {
        var owner = owner(enterpriseId, actor);
        var project = lookup.project(owner, projectId);
        var desktop = profiles.forOwner(owner).desktopHistory(owner, project.runtimeId());
        if (project.codexProjectId() == null) throw new ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND);
        return sessionDetail(stepsTurnId, stepId -> desktop.read(chatId, project, stepsTurnId, stepId));
    }

    @GetMapping("/projects/folders") @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "runtimeId", style = "applicationIdStyle")
    @Field(param = "localDirectory", required = false, style = "runtimeLocalDirectoryStyle")
    @Field(param = "projectCatalog", required = false, style = "booleanStyle")
    ResponseEntity<ApiResponse<List<String>>> projectFolders(@PathVariable String enterpriseId, @RequestParam UUID runtimeId,
            @RequestParam(required = false) String localDirectory, Authentication actor) {
        var owner = owner(enterpriseId, actor);
        boolean catalog = Boolean.TRUE.equals(FieldValues.from(request).get("projectCatalog", Boolean.class));
        if (catalog == (localDirectory != null))
            throw new ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "请选择项目清单或指定本机文件夹");
        return response(catalog ? projects.nativeProjectDirectories(owner, runtimeId)
                : projects.folders(owner, runtimeId, localDirectory));
    }

    @PutMapping(value = "/projects/{projectId}", consumes = MediaType.APPLICATION_JSON_VALUE) @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "projectId", style = "applicationIdStyle")
    @Field(param = "name", style = "runtimeConnectionNameStyle")
    @Field(param = "runtimeId", style = "applicationIdStyle")
    @Field(param = "localDirectory", style = "runtimeLocalDirectoryStyle")
    @Field(param = "repositoryId", style = "fileRepositoryIdStyle")
    @Field(param = "repositoryDirectory", style = "fileKeyStyle")
    @Field(param = "version", style = "fileStoragePolicyRevisionStyle")
    @Field(param = "archived", required = false, style = "booleanStyle")
    ResponseEntity<ApiResponse<ExecutionProjects.Project>> saveProject(@PathVariable String enterpriseId,
            @PathVariable UUID projectId, @RequestBody ExecutionProjects.Settings settings, Authentication actor) {
        var owner = owner(enterpriseId, actor);
        if (Boolean.TRUE.equals(settings.archived())) profiles.forOwner(owner).requireIdleProject(owner, projectId);
        return response(projects.save(owner, projectId, settings, actor));
    }

    @DeleteMapping("/projects/{projectId}") @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "projectId", style = "applicationIdStyle")
    @Field(param = "version", style = "fileStoragePolicyRevisionStyle")
    ResponseEntity<ApiResponse<Boolean>> removeProject(@PathVariable String enterpriseId, @PathVariable UUID projectId,
            @RequestParam long version, Authentication actor) {
        var owner = owner(enterpriseId, actor);
        profiles.forOwner(owner).requireIdleProject(owner, projectId);
        projects.remove(owner, projectId, version);
        return response(true);
    }

    record ProjectPin(boolean pinned) {}

    @PutMapping(value = "/projects/{projectId}/pin", consumes = MediaType.APPLICATION_JSON_VALUE) @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "projectId", style = "applicationIdStyle")
    @Field(param = "pinned", style = "agentProjectPinnedStyle")
    ResponseEntity<ApiResponse<Boolean>> pinProject(@PathVariable String enterpriseId, @PathVariable UUID projectId,
            @RequestBody ProjectPin body, Authentication actor) {
        var owner = owner(enterpriseId, actor);
        var project = lookup.project(owner, projectId);
        if (project.codexProjectId() == null) throw new ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND);
        project.requireActive();
        profiles.forOwner(owner).desktopHistory(owner, project.runtimeId()).setProjectPin(project.codexProjectId(), body.pinned());
        return response(body.pinned());
    }

    record MarkRead(UUID projectId, String expectedRevision) {}

    @PutMapping(value = "/{chatId}/read-state", consumes = MediaType.APPLICATION_JSON_VALUE) @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "chatId", style = "applicationIdStyle")
    @Field(param = "projectId", required = false, style = "applicationIdStyle")
    @Field(param = "expectedRevision", style = "agentReadRevisionStyle")
    ResponseEntity<ApiResponse<Boolean>> markRead(@PathVariable String enterpriseId, @PathVariable UUID chatId,
            @RequestBody MarkRead body, Authentication actor) {
        var owner = detailOwner(enterpriseId, actor,
                body.projectId() == null ? "/{chatId}" : "/projects/{projectId}/sessions/{chatId}");
        var project = body.projectId() == null ? null : lookup.project(owner, body.projectId());
        profiles.forOwner(owner).markRead(owner, chatId, project, body.expectedRevision());
        return response(true);
    }

    @GetMapping("/concurrency") @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    ResponseEntity<ApiResponse<List<AgentExecutionSessions.RuntimeConcurrency>>> concurrency(@PathVariable String enterpriseId, Authentication actor) {
        var owner = owner(enterpriseId, actor);
        return response(profiles.forOwner(owner).concurrency(owner));
    }

    @GetMapping("/{chatId}") @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "chatId", style = "applicationIdStyle")
    @Field(param = "stepsTurnId", required = false, style = "applicationIdStyle")
    @Field(param = "commandPreviews", required = false, style = "booleanStyle")
    @Field(param = "commandStepId", required = false, style = "agentCommandStepIdStyle")
    ResponseEntity<ApiResponse<AgentExecutionSessions.Detail>> detail(@PathVariable String enterpriseId,
            @PathVariable UUID chatId, @RequestParam(required = false) UUID stepsTurnId, Authentication actor) {
        var owner = owner(enterpriseId, actor);
        return sessionDetail(stepsTurnId, stepId -> profiles.forOwner(owner).detail(owner, chatId, stepsTurnId, stepId));
    }

    // Keep both existing handler signatures and their interface grants.
    private ResponseEntity<ApiResponse<AgentExecutionSessions.Detail>> sessionDetail(UUID turnId,
            java.util.function.Function<String, AgentExecutionSessions.Detail> read) {
        var fields = FieldValues.from(request);
        boolean previews = Boolean.TRUE.equals(fields.get("commandPreviews", Boolean.class));
        String stepId = fields.get("commandStepId", String.class);
        if (!previews && stepId == null) return response(read.apply(null));
        if (turnId == null || previews && stepId != null)
            throw new ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "请选择一轮步骤，并单独读取命令列表或详情");
        return response(read.apply(stepId).withCommands(turnId, stepId));
    }

    @GetMapping("/{chatId}/turns/{runId}/images/{imageId}") @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "chatId", style = "applicationIdStyle")
    @Field(param = "runId", style = "applicationIdStyle")
    @Field(param = "imageId", style = "agentImageIdStyle")
    ResponseEntity<byte[]> image(@PathVariable String enterpriseId, @PathVariable UUID chatId,
            @PathVariable UUID runId, @PathVariable String imageId, Authentication actor) {
        var owner = detailOwner(enterpriseId, actor, "/{chatId}");
        return download(profiles.forOwner(owner).image(owner, chatId, runId, imageId));
    }

    @GetMapping("/projects/{projectId}/sessions/{chatId}/turns/{runId}/images/{imageId}") @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "projectId", style = "applicationIdStyle")
    @Field(param = "chatId", style = "applicationIdStyle")
    @Field(param = "runId", style = "applicationIdStyle")
    @Field(param = "imageId", style = "agentImageIdStyle")
    ResponseEntity<byte[]> projectImage(@PathVariable String enterpriseId, @PathVariable UUID projectId,
            @PathVariable UUID chatId, @PathVariable UUID runId, @PathVariable String imageId, Authentication actor) {
        var owner = detailOwner(enterpriseId, actor, "/projects/{projectId}/sessions/{chatId}");
        var project = lookup.project(owner, projectId);
        if (project.codexProjectId() == null) throw new ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND);
        var history = profiles.forOwner(owner).desktopHistory(owner, project.runtimeId());
        return download(history.image(chatId, project, runId, imageId));
    }

    @GetMapping("/{chatId}/turns/{runId}/files/{fileId}") @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "chatId", style = "applicationIdStyle")
    @Field(param = "runId", style = "applicationIdStyle")
    @Field(param = "fileId", style = "agentTurnFileIdStyle")
    void file(@PathVariable String enterpriseId, @PathVariable UUID chatId, @PathVariable UUID runId,
              @PathVariable String fileId, Authentication actor, HttpServletResponse response) {
        var owner = detailOwner(enterpriseId, actor, "/{chatId}");
        profiles.forOwner(owner).file(owner, chatId, runId, fileId, destination(response));
    }

    @GetMapping("/projects/{projectId}/sessions/{chatId}/turns/{runId}/files/{fileId}") @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "projectId", style = "applicationIdStyle")
    @Field(param = "chatId", style = "applicationIdStyle")
    @Field(param = "runId", style = "applicationIdStyle")
    @Field(param = "fileId", style = "agentTurnFileIdStyle")
    void projectFile(@PathVariable String enterpriseId, @PathVariable UUID projectId, @PathVariable UUID chatId,
                     @PathVariable UUID runId, @PathVariable String fileId, Authentication actor,
                     HttpServletResponse response) {
        var owner = detailOwner(enterpriseId, actor, "/projects/{projectId}/sessions/{chatId}");
        var project = lookup.project(owner, projectId);
        if (project.codexProjectId() == null) throw new ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND);
        var history = profiles.forOwner(owner).desktopHistory(owner, project.runtimeId());
        history.file(chatId, project, runId, fileId, destination(response));
    }

    private static TurnOutput.Destination destination(HttpServletResponse response) {
        return (name, length) -> {
            response.setContentType(MediaType.APPLICATION_OCTET_STREAM_VALUE);
            response.setContentLength(length);
            response.setHeader("Content-Disposition", ContentDisposition.attachment()
                    .filename(name, StandardCharsets.UTF_8).build().toString());
            response.setHeader("Cache-Control", "no-store");
            response.setHeader("X-Content-Type-Options", "nosniff");
            return response.getOutputStream();
        };
    }

    private AgentExecutionSessions.Owner detailOwner(String tenant, Authentication actor, String detail) {
        var owner = owner(tenant, actor);
        if (!access.requireHttp(Domain.tenant(tenant), actor, "GET",
                "/api/v1/enterprises/{enterpriseId}/agent-executions" + detail, "enterprise.agent-execution.run"))
            throw new AccessDeniedException("智能体使用权限不足");
        return owner;
    }

    private static ResponseEntity<byte[]> download(GeneratedImage image) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                // A fixed filename would override the original name on the chat's download link.
                .header("Content-Disposition", "attachment")
                .header("X-Content-Type-Options", "nosniff")
                .contentType(new MediaType("image", image.format())).body(image.bytes());
    }

    @PostMapping("/{chatId}/branches/{branchRequestId}") @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "chatId", style = "applicationIdStyle")
    @Field(param = "branchRequestId", style = "applicationIdStyle")
    ResponseEntity<ApiResponse<AgentExecutionSessions.Summary>> createBranch(@PathVariable String enterpriseId,
            @PathVariable UUID chatId, @PathVariable UUID branchRequestId, Authentication actor) {
        var owner = owner(enterpriseId, actor);
        return response(profiles.forOwner(owner).createBranch(owner, chatId, branchRequestId));
    }

    private static final VirtualThreadTaskExecutor updateReaders = new VirtualThreadTaskExecutor("agent-update-");

    @GetMapping("/{chatId}/turns/{runId}/updates") @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "chatId", style = "applicationIdStyle")
    @Field(param = "runId", style = "applicationIdStyle")
    @Field(param = "revision", style = "fileStoragePolicyRevisionStyle")
    WebAsyncTask<ResponseEntity<ApiResponse<AgentExecutionSessions.TurnUpdate>>> updates(
            @PathVariable String enterpriseId, @PathVariable UUID chatId, @PathVariable UUID runId,
            @RequestParam long revision, Authentication actor) {
        var owner = owner(enterpriseId, actor);
        var execution = profiles.forOwner(owner);
        var id = requestId.currentRequestId();
        return new WebAsyncTask<>(5000L, updateReaders, () -> ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(execution.awaitUpdate(owner, chatId, runId, revision), id)));
    }

    record Instruction(String prompt, String model, String effort, AgentRuntime.PermissionPolicy permissionPolicy, UUID runtimeId, String serviceTier, UUID projectId) {}

    @PostMapping("/{chatId}/turns/{runId}/suggestion") @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "chatId", style = "applicationIdStyle")
    @Field(param = "runId", style = "applicationIdStyle")
    ResponseEntity<ApiResponse<AgentExecutionSessions.Suggestion>> suggestion(@PathVariable String enterpriseId,
            @PathVariable UUID chatId, @PathVariable UUID runId, Authentication actor) {
        var owner = owner(enterpriseId, actor);
        return response(profiles.forOwner(owner).suggestion(owner, chatId, runId));
    }

    @PostMapping(value = "/{chatId}/turns/{runId}", consumes = MediaType.APPLICATION_JSON_VALUE) @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "chatId", style = "applicationIdStyle")
    @Field(param = "runId", style = "applicationIdStyle")
    @Field(param = "projectId", required = false, style = "applicationIdStyle")
    @Field(param = "runtimeId", required = false, style = "applicationIdStyle")
    @Field(param = "prompt", style = "agentPromptStyle")
    @Field(param = "model", required = false, style = "agentModelStyle")
    @Field(param = "effort", required = false, style = "agentEffortStyle")
    @Field(param = "serviceTier", required = false, style = "agentServiceTierStyle")
    @Field(param = "permissionPolicy", required = false, style = "agentPermissionPolicyStyle")
    ResponseEntity<ApiResponse<AgentExecutionSessions.Detail>> submit(@PathVariable String enterpriseId,
            @PathVariable UUID chatId, @PathVariable UUID runId, @RequestBody Instruction body, Authentication actor) {
        var owner = owner(enterpriseId, actor);
        return response(profiles.forOwner(owner).submit(owner, chatId, runId, body.prompt().strip(), body.model(), body.effort(),
                body.permissionPolicy(), TurnAttachments.EMPTY, body.runtimeId(), body.serviceTier(),
                lookup.projectForTurn(owner, chatId, body.projectId()), notifications.onSuccess(actor)));
    }

    @PostMapping(value = "/{chatId}/turns/{runId}/attachments", consumes = MediaType.MULTIPART_FORM_DATA_VALUE) @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "chatId", style = "applicationIdStyle")
    @Field(param = "runId", style = "applicationIdStyle")
    @Field(param = "projectId", required = false, style = "applicationIdStyle")
    @Field(param = "runtimeId", required = false, style = "applicationIdStyle")
    @Field(param = "prompt", required = false, style = "agentPromptStyle")
    @Field(param = "model", required = false, style = "agentModelStyle")
    @Field(param = "effort", required = false, style = "agentEffortStyle")
    @Field(param = "serviceTier", required = false, style = "agentServiceTierStyle")
    @Field(param = "permissionPolicy", required = false, style = "agentPermissionPolicyStyle")
    ResponseEntity<ApiResponse<AgentExecutionSessions.Detail>> submitAttachments(@PathVariable String enterpriseId,
            @PathVariable UUID chatId, @PathVariable UUID runId, FieldValues fields,
            @RequestPart("files") List<MultipartFile> files, Authentication actor) throws IOException {
        var owner = owner(enterpriseId, actor);
        var attachments = TurnAttachments.receive(files);
        try {
            String prompt = fields.get("prompt", String.class);
            String policy = fields.get("permissionPolicy", String.class);
            return response(profiles.forOwner(owner).submit(owner, chatId, runId, prompt == null ? "请查看附件。" : prompt.strip(),
                    fields.get("model", String.class), fields.get("effort", String.class),
                    policy == null ? AgentRuntime.PermissionPolicy.ASK : AgentRuntime.PermissionPolicy.valueOf(policy), attachments,
                    fields.get("runtimeId", String.class) == null ? null : UUID.fromString(fields.get("runtimeId", String.class)),
                    fields.get("serviceTier", String.class), lookup.projectForTurn(owner, chatId, fields.get("projectId", String.class) == null ? null
                            : UUID.fromString(fields.get("projectId", String.class))), notifications.onSuccess(actor)));
        } finally {
            if (!attachments.retained) attachments.remove();
        }
    }

    @PostMapping("/{chatId}/turns/{runId}:stop") @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "chatId", style = "applicationIdStyle")
    @Field(param = "runId", style = "applicationIdStyle")
    ResponseEntity<ApiResponse<AgentRuntime.ControlReceipt>> stop(@PathVariable String enterpriseId,
            @PathVariable UUID chatId, @PathVariable UUID runId, Authentication actor) {
        var owner = owner(enterpriseId, actor);
        return response(profiles.forOwner(owner).stop(owner, chatId, runId).toCompletableFuture().join());
    }

    record ApprovalReply(boolean allow) {}

    @PostMapping(value = "/{chatId}/turns/{runId}/approvals/{approvalId}", consumes = MediaType.APPLICATION_JSON_VALUE) @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "chatId", style = "applicationIdStyle")
    @Field(param = "runId", style = "applicationIdStyle")
    @Field(param = "approvalId", style = "applicationIdStyle")
    @Field(param = "allow", style = "runtimeConnectionEnabledStyle")
    ResponseEntity<ApiResponse<AgentRuntime.ControlReceipt>> approve(@PathVariable String enterpriseId,
            @PathVariable UUID chatId, @PathVariable UUID runId, @PathVariable UUID approvalId,
            @RequestBody ApprovalReply reply, Authentication actor) {
        var owner = owner(enterpriseId, actor);
        return response(profiles.forOwner(owner).approve(owner, chatId, runId, approvalId, reply.allow())
                .toCompletableFuture().join());
    }

    @ExceptionHandler(ResponseStatusException.class) @RawResponse
    ResponseEntity<ApiResponse<Void>> rejected(ResponseStatusException error) {
        int status = error.getStatusCode().value();
        ReturnCode code = switch (status) {
            case 404 -> SampleTransportReturnCode.AGENT_RESOURCE_MISSING;
            case 409 -> error.getCause() instanceof SummerException failure
                    ? failure.returnCode() : SampleTransportReturnCode.AGENT_EXECUTION_CONFLICT;
            case 503 -> SampleTransportReturnCode.DEPENDENCY_UNAVAILABLE;
            default -> MvcReturnCode.forStatus(status);
        };
        if (code == SampleTransportReturnCode.AGENT_RUNTIME_OFFLINE) status = 503;
        String message = error.getReason();
        if (message == null && status == 404) message = "执行会话不存在或已过期";
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .body(ApiResponse.<Void>failure(code, message)
                        .withRequestId(requestId.currentRequestId()));
    }

    private AgentExecutionSessions.Owner owner(String tenant, Authentication actor) {
        if (!access.requirePreservingDenial(Domain.tenant(tenant), actor, "智能体使用权限不足", "enterprise.agent-execution.run"))
            throw new AccessDeniedException("智能体使用权限不足");
        return new AgentExecutionSessions.Owner(tenant, actor.getName());
    }

    private <T> ResponseEntity<ApiResponse<T>> response(T data) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(data, requestId.currentRequestId()));
    }
}

record AgentProjectLookup(AgentExecutionProfiles profiles, ExecutionProjects projects) {
    ProjectFiles.ProjectRef fileProject(AgentExecutionSessions.Owner owner, UUID id) {
        var saved = projects.findOwned(owner, id);
        // Persisted grants and cloud projects must work without a live desktop connection.
        var resolved = saved == null ? project(owner, id) : saved;
        return profiles.forOwner(owner).fileReference(owner, resolved.requireActive());
    }

    ExecutionProjects.Project projectForTurn(AgentExecutionSessions.Owner owner, UUID chatId, UUID requested) {
        if (requested != null) return project(owner, requested).requireActive();
        var binding = profiles.forOwner(owner).chatProject(owner, chatId);
        if (binding == null) return null;
        if (binding.mappedDirectory()) return project(owner, binding.id()).requireActive();
        // Manual sessions keep their original workspace after a mapping is
        // removed or edited. An archive still applies to their next turn.
        var saved = projects.findOwned(owner, binding.id());
        if (saved != null) saved.requireActive();
        return null;
    }

    ExecutionProjects.Project project(AgentExecutionSessions.Owner owner, UUID id) {
        var execution = profiles.forOwner(owner);
        if (!execution.remoteProfile()) return projects.get(owner, id);
        return execution.projects(owner, projects.list(owner)).stream().filter(item -> item.id().equals(id)).findFirst()
                .orElseThrow(() -> new ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND, "Codex 项目不存在"));
    }

}
