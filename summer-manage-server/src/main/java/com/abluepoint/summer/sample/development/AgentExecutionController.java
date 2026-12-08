package com.abluepoint.summer.sample.development;

import com.abluepoint.summer.common.response.ApiError;
import com.abluepoint.summer.common.response.ApiResponse;
import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.api.RawResponse;
import com.abluepoint.summer.mvc.request.RequestIdAccessor;
import com.abluepoint.summer.sample.resource.BusinessResourceAccess;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import com.abluepoint.summer.mvc.validate.FieldValues;
import org.springframework.web.multipart.MultipartFile;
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

@RestController
@RequestMapping("/api/v1/enterprises/{enterpriseId}/agent-executions")
@PreAuthorize("isAuthenticated()")
class AgentExecutionController {
    private final ExecutionProjects projects;
    private final AgentExecutionProfiles profiles;
    private final BusinessResourceAccess access;
    private final RequestIdAccessor requestId;

    AgentExecutionController(ExecutionProjects projects, AgentExecutionProfiles profiles, BusinessResourceAccess access, RequestIdAccessor requestId) {
        this.projects = projects;
        this.profiles = profiles;
        this.access = access;
        this.requestId = requestId;
    }

    @GetMapping @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    ResponseEntity<ApiResponse<AgentExecutionSessions.Index>> list(@PathVariable String enterpriseId, Authentication actor) {
        var owner = owner(enterpriseId, actor);
        return response(profiles.forOwner(owner).list(owner, projects.list(owner)));
    }

    @GetMapping("/projects/codex") @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    ResponseEntity<ApiResponse<List<CodexDesktopHistory.Source>>> codexProjects(@PathVariable String enterpriseId, Authentication actor) {
        var owner = owner(enterpriseId, actor);
        return response(profiles.forOwner(owner).desktopHistory(owner).projects());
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
        var source = profiles.forOwner(owner).desktopHistory(owner).projects().stream().filter(p -> p.id().equals(sourceId))
                .findFirst().orElseThrow(() -> new ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND, "Codex 项目不存在"));
        return response(projects.importProject(owner, source, mapping, actor));
    }

    @GetMapping("/projects/{projectId}/sessions/{chatId}") @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "projectId", style = "applicationIdStyle")
    @Field(param = "chatId", style = "applicationIdStyle")
    @Field(param = "stepsTurnId", required = false, style = "applicationIdStyle")
    ResponseEntity<ApiResponse<AgentExecutionSessions.Detail>> codexSession(@PathVariable String enterpriseId, @PathVariable UUID projectId,
            @PathVariable UUID chatId, @RequestParam(required = false) UUID stepsTurnId, Authentication actor) {
        var owner = owner(enterpriseId, actor);
        var desktop = profiles.forOwner(owner).desktopHistory(owner);
        var project = projects.get(owner, projectId);
        if (project.codexProjectId() == null) throw new ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND);
        return response(desktop.read(chatId, project, stepsTurnId));
    }

    @GetMapping("/projects/folders") @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "runtimeId", style = "applicationIdStyle")
    @Field(param = "localDirectory", style = "runtimeLocalDirectoryStyle")
    ResponseEntity<ApiResponse<List<String>>> projectFolders(@PathVariable String enterpriseId, @RequestParam UUID runtimeId,
            @RequestParam String localDirectory, Authentication actor) {
        return response(projects.folders(owner(enterpriseId, actor), runtimeId, localDirectory));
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
    ResponseEntity<ApiResponse<ExecutionProjects.Project>> saveProject(@PathVariable String enterpriseId,
            @PathVariable UUID projectId, @RequestBody ExecutionProjects.Settings settings, Authentication actor) {
        return response(projects.save(owner(enterpriseId, actor), projectId, settings, actor));
    }

    @DeleteMapping("/projects/{projectId}") @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "projectId", style = "applicationIdStyle")
    @Field(param = "version", style = "fileStoragePolicyRevisionStyle")
    ResponseEntity<ApiResponse<Boolean>> removeProject(@PathVariable String enterpriseId, @PathVariable UUID projectId,
            @RequestParam long version, Authentication actor) {
        projects.remove(owner(enterpriseId, actor), projectId, version);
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
    ResponseEntity<ApiResponse<AgentExecutionSessions.Detail>> detail(@PathVariable String enterpriseId,
            @PathVariable UUID chatId, @RequestParam(required = false) UUID stepsTurnId, Authentication actor) {
        var owner = owner(enterpriseId, actor);
        return response(profiles.forOwner(owner).detail(owner, chatId, stepsTurnId));
    }

    @GetMapping("/{chatId}/turns/{runId}/document") @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "chatId", style = "applicationIdStyle")
    @Field(param = "runId", style = "applicationIdStyle")
    @Field(param = "offset", style = "requestIntegerParameterStyle")
    void document(@PathVariable String enterpriseId, @PathVariable UUID chatId, @PathVariable UUID runId,
                  @RequestParam int offset, Authentication actor, jakarta.servlet.http.HttpServletResponse response) throws IOException {
        var owner = owner(enterpriseId, actor);
        try (var file = profiles.forOwner(owner).document(owner, chatId, runId, offset)) {
            response.setHeader("Cache-Control", "no-store");
            response.setHeader("X-Content-Type-Options", "nosniff");
            response.setContentType(MediaType.APPLICATION_OCTET_STREAM_VALUE);
            response.setContentLengthLong(file.size());
            response.setHeader("Content-Disposition", org.springframework.http.ContentDisposition.attachment()
                    .filename(file.name(), java.nio.charset.StandardCharsets.UTF_8).build().toString());
            file.content().transferTo(response.getOutputStream());
        }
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
                projectForTurn(owner, chatId, body.projectId())));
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
            return response(profiles.forOwner(owner).submit(owner, chatId, runId, prompt == null ? "请查看附件。" : prompt.strip(),
                    fields.get("model", String.class), fields.get("effort", String.class),
                    fields.get("permissionPolicy", String.class) == null ? AgentRuntime.PermissionPolicy.ASK
                            : AgentRuntime.PermissionPolicy.valueOf(fields.get("permissionPolicy", String.class)), attachments,
                    fields.get("runtimeId", String.class) == null ? null : UUID.fromString(fields.get("runtimeId", String.class)),
                    fields.get("serviceTier", String.class), projectForTurn(owner, chatId, fields.get("projectId", String.class) == null ? null
                            : UUID.fromString(fields.get("projectId", String.class)))));
        } finally {
            if (!attachments.retained) attachments.remove();
        }
    }

    private ExecutionProjects.Project projectForTurn(AgentExecutionSessions.Owner owner, UUID chatId, UUID requested) {
        UUID id = requested == null ? profiles.forOwner(owner).mappedProjectId(owner, chatId) : requested;
        return id == null ? null : projects.get(owner, id);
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
        String message = error.getReason() == null ? "执行会话不存在或已过期" : error.getReason();
        return ResponseEntity.status(error.getStatusCode()).cacheControl(CacheControl.noStore())
                .body(ApiResponse.failure(new ApiError("AGENT_EXECUTION_REJECTED", message, List.of()), requestId.currentRequestId()));
    }

    private AgentExecutionSessions.Owner owner(String tenant, Authentication actor) {
        if (!access.requirePreservingDenial(Domain.enterprise(tenant), actor, "Agent 执行权限不足", "enterprise.agent-execution.run"))
            throw new AccessDeniedException("Agent 执行权限不足");
        return new AgentExecutionSessions.Owner(tenant, actor.getName());
    }

    private <T> ResponseEntity<ApiResponse<T>> response(T data) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(data, requestId.currentRequestId()));
    }
}
