package com.abluepoint.summer.sample.task;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.validate.FieldValidationException;

import com.abluepoint.summer.common.response.ApiResponse;
import com.abluepoint.summer.mvc.api.RawResponse;
import com.abluepoint.summer.mvc.request.RequestIdAccessor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/platform/tasks")
class TaskSchedulerController implements FieldValidationException.Mapper {
    @Override
    public FieldValidationException mapFieldFailure(String action, FieldValidationException failure) {
        if (!"create".equals(action) && !"update".equals(action)) return failure;
        String message = switch (failure.violations().getFirst().field()) {
            case "name" -> "create".equals(action) ? "Task name is required" : "Task name or cron expression is invalid";
            case "cronExpression" -> "Cron expression is invalid";
            case "maxRetries" -> "maxRetries must be between 0 and 10";
            case "timeoutMs" -> "timeoutMs must be between 1000 and 300000";
            case "parameters" -> "Task parameters are invalid";
            default -> null;
        };
        // The public task contract returns a single message, including for missing required fields.
        return message == null ? failure : new FieldValidationException(TaskReturnCode.INVALID, List.of(), message, null);
    }


    private final TaskSchedulerService service;
    private final RequestIdAccessor requestId;
    private final jakarta.servlet.http.HttpServletRequest http;

    TaskSchedulerController(TaskSchedulerService service, RequestIdAccessor requestId, jakarta.servlet.http.HttpServletRequest http) {
        this.service = service;
        this.requestId = requestId;
        this.http = http;
    }

    @Field(param = "previewCron", required = false, style = "requestTextStyle")
    @GetMapping
    @RawResponse
    @PreAuthorize("@businessMethodAccess.require(authentication, 'platform.tasks.read')")
    ResponseEntity<ApiResponse<Map<String, Object>>> list() {
        String preview = http.getParameter("previewCron");
        if (preview != null) return body(HttpStatus.OK, service.preview(preview));
        return body(HttpStatus.OK, Map.of("items", service.list()));
    }

    @GetMapping("/types")
    @RawResponse
    @PreAuthorize("@businessMethodAccess.require(authentication, 'platform.tasks.read')")
    ResponseEntity<ApiResponse<List<TrustedTaskTypeView>>> types() { return body(HttpStatus.OK, service.types()); }

    @Field(param = "name", style = "requiredTextStyle")
    @Field(param = "taskType", style = "requestTextStyle")
    @Field(param = "cronExpression", style = "requestTextStyle")
    @Field(param = "parameters", required = false, nullable = true, style = "requestObjectStyle")
    @Field(param = "maxRetries", required = false, nullable = true, style = "taskRetriesStyle")
    @Field(param = "timeoutMs", required = false, nullable = true, style = "taskTimeoutStyle")
    @PostMapping
    @RawResponse
    @PreAuthorize("@businessMethodAccess.require(authentication, 'platform.tasks.write')")
    ResponseEntity<ApiResponse<TaskView>> create(@RequestBody TaskCreateRequest request, Authentication authentication) {
        String creationKey = http.getHeader("Idempotency-Key");
        TaskView result = service.create(request, rid(), creationKey, authentication); return body(HttpStatus.CREATED, result, result.version());
    }

    @Field(param = "taskId", style = "requestTextStyle")
    @Field(param = "name", required = false, nullable = true, style = "requiredTextStyle")
    @Field(param = "cronExpression", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "parameters", required = false, nullable = true, style = "requestObjectStyle")
    @Field(param = "maxRetries", required = false, nullable = true, style = "taskRetriesStyle")
    @Field(param = "timeoutMs", required = false, nullable = true, style = "taskTimeoutStyle")
    @PatchMapping("/{taskId}")
    @RawResponse
    @PreAuthorize("@businessMethodAccess.require(authentication, 'platform.tasks.write')")
    ResponseEntity<ApiResponse<TaskView>> update(@PathVariable String taskId,
                                                   @RequestHeader(value = "If-Match", required = false) String ifMatch,
                                                   @RequestBody TaskUpdateRequest request, Authentication authentication) {
        TaskView result = service.update(taskId, request, ifMatch, rid(), authentication); return body(HttpStatus.OK, result, result.version());
    }

    @Field(param = "taskId", style = "requestTextStyle")
    @PostMapping("/{taskId}:pause")
    @RawResponse @PreAuthorize("@businessMethodAccess.require(authentication, 'platform.tasks.write')")
    ResponseEntity<ApiResponse<TaskView>> pause(@PathVariable String taskId,
                                                 @RequestHeader(value = "If-Match", required = false) String ifMatch, Authentication authentication) {
        return status(taskId, TaskStatus.PAUSED, ifMatch, authentication);
    }

    @Field(param = "taskId", style = "requestTextStyle")
    @PostMapping("/{taskId}:resume")
    @RawResponse @PreAuthorize("@businessMethodAccess.require(authentication, 'platform.tasks.write')")
    ResponseEntity<ApiResponse<TaskView>> resume(@PathVariable String taskId,
                                                  @RequestHeader(value = "If-Match", required = false) String ifMatch, Authentication authentication) {
        return status(taskId, TaskStatus.ACTIVE, ifMatch, authentication);
    }

    @Field(param = "taskId", style = "requestTextStyle")
    @PostMapping("/{taskId}:trigger")
    @RawResponse @PreAuthorize("@businessMethodAccess.require(authentication, 'platform.tasks.write')")
    ResponseEntity<ApiResponse<Map<String, String>>> trigger(@PathVariable String taskId,
                                                               @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
                                                               Authentication authentication) {
        service.trigger(taskId, idempotencyKey, rid(), authentication); return body(HttpStatus.ACCEPTED, Map.of("taskId", taskId, "status", "TRIGGERED"));
    }

    @Field(param = "taskId", style = "requestTextStyle")
    @GetMapping("/{taskId}/executions")
    @RawResponse @PreAuthorize("@businessMethodAccess.require(authentication, 'platform.tasks.read')")
    ResponseEntity<ApiResponse<TaskExecutionPage>> executions(@PathVariable String taskId) {
        return body(HttpStatus.OK, service.executions(taskId));
    }

    private ResponseEntity<ApiResponse<TaskView>> status(String taskId, TaskStatus status, String ifMatch, Authentication auth) {
        TaskView result = service.setStatus(taskId, status, ifMatch, rid(), auth); return body(HttpStatus.OK, result, result.version());
    }

    private String rid() { return requestId.currentRequestId(); }
    private <T> ResponseEntity<ApiResponse<T>> body(HttpStatus status, T data) { return body(status, data, null); }
    private <T> ResponseEntity<ApiResponse<T>> body(HttpStatus status, T data, Long version) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(status).header("X-Request-Id", rid());
        if (version != null) builder.header("ETag", "\"" + version + "\"");
        return builder.body(ApiResponse.success(data, rid()));
    }
}
