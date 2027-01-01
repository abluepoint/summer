package com.abluepoint.summer.sample.task;

import com.abluepoint.summer.sample.error.IdempotencyKey;
import com.abluepoint.summer.sample.numbering.BusinessNumbers;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import org.apache.commons.codec.digest.DigestUtils;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.sample.error.SampleTransportReturnCode;
import com.abluepoint.summer.sample.customer.CustomerAuditService;
import org.quartz.*;
import org.springframework.context.event.EventListener;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.*;

@Service
class TaskSchedulerService {
    private static final String GROUP = "summer-task";
    private final TaskDefinitionRepository definitions;
    private final TaskExecutionRepository executions;
    private final TaskAttemptRepository attempts;
    private final TaskTriggerReceiptRepository triggerReceipts;
    private final TrustedTaskRegistry registry;
    private final Scheduler scheduler;
    private final ObjectMapper objectMapper;
    private final CustomerAuditService audit;
    private final BusinessNumbers numbers;

    TaskSchedulerService(TaskDefinitionRepository definitions, TaskExecutionRepository executions,
                         TaskAttemptRepository attempts, TaskTriggerReceiptRepository triggerReceipts,
                         TrustedTaskRegistry registry, Scheduler scheduler, ObjectMapper objectMapper,
                         CustomerAuditService audit, BusinessNumbers numbers) {
        this.numbers = numbers;
        this.definitions = definitions; this.executions = executions; this.attempts = attempts; this.triggerReceipts = triggerReceipts; this.registry = registry;
        this.scheduler = scheduler; this.objectMapper = objectMapper; this.audit = audit;
    }

    @EventListener(ApplicationReadyEvent.class)
    void schedulePersistedTasks() {
        retireLegacySchedules();
        reconcileSchedules(true);
        JobKey recovery = new JobKey("trigger-recovery", "summer-internal");
        try {
            scheduler.scheduleJob(JobBuilder.newJob(TaskTriggerRecoveryJob.class).withIdentity(recovery).requestRecovery().build(),
                    TriggerBuilder.newTrigger().withIdentity("trigger-recovery", "summer-internal").forJob(recovery)
                            .withSchedule(SimpleScheduleBuilder.simpleSchedule().withIntervalInSeconds(5).repeatForever()).build());
        } catch (ObjectAlreadyExistsException alreadyScheduled) {
            // One clustered maintenance job services receipts reserved by every application node.
        } catch (SchedulerException unavailable) {
            throw SummerException.withMessage(TaskReturnCode.CONFLICT, "Task scheduler unavailable", unavailable);
        }
    }

    @org.springframework.transaction.event.TransactionalEventListener
    void pluginChanged(com.abluepoint.summer.sample.resource.PluginPublications.NavigationChanged event) {
        reconcileSchedules(false);
    }

    private void retireLegacySchedules() {
        try {
            // Older schedulers used a separate group for each tenant. Never adopt those jobs.
            for (var key : scheduler.getJobKeys(org.quartz.impl.matchers.GroupMatcher.jobGroupStartsWith(GROUP + "-"))) {
                if (!key.getName().startsWith("task-")) continue;
                var job = scheduler.getJobDetail(key);
                if (job != null && job.getJobClass() == QuartzTaskJob.class
                        && key.getName().equals("task-" + job.getJobDataMap().getString("taskId"))) {
                    scheduler.deleteJob(key);
                }
            }
        } catch (SchedulerException unavailable) {
            throw SummerException.withMessage(TaskReturnCode.CONFLICT, "Cannot retire old schedules", unavailable);
        }
    }

    private void reconcileSchedules(boolean startup) {
        var active = definitions.findAllByStatus(TaskStatus.ACTIVE);
        if (active.isEmpty()) return;
        var catalog = registry.catalog();
        for (var task : active) {
            if (!startup && !task.taskType().startsWith("p:")) continue;
            try {
                if (TrustedTaskRegistry.available(catalog.get(task.taskType()))) scheduleExisting(task);
                else scheduler.deleteJob(jobKey(task));
            } catch (SchedulerException | SummerException failure) {
                org.slf4j.LoggerFactory.getLogger(getClass()).warn("Cannot reconcile scheduled task {}", task.taskId(), failure);
            }
        }
    }

    @Transactional(readOnly = true)
    List<TaskView> list() {
        var tasks = definitions.findAllByOrderByUpdatedAtDesc();
        if (tasks.isEmpty()) return List.of();
        var catalog = registry.catalog();
        Map<String, List<TaskRunSummary>> runs = new HashMap<>();
        for (var run : executions.recentRuns())
            runs.computeIfAbsent(run.taskId(), ignored -> new ArrayList<>()).add(new TaskRunSummary(
                    run.status().name(), run.startedAt(), run.finishedAt(), run.failureCode()));
        return tasks.stream().map(task -> view(task, catalog.get(task.taskType()),
                runs.getOrDefault(task.taskId(), List.of()))).toList();
    }

    TaskView create(TaskCreateRequest request, String requestId, String creationKey,
                    org.springframework.security.core.Authentication authentication) {
        if (request == null || request.name() == null || request.name().isBlank() || request.name().trim().length() > 200)
            throw SummerException.withMessage(TaskReturnCode.INVALID, "Task name is required");
        var values = registry.normalize(request.taskType(), request.parameters());
        preview(request.cronExpression());
        retries(request.maxRetries());
        timeout(request.timeoutMs());
        String serialized = json(values);
        String key = creationKey == null ? null : DigestUtils.sha256Hex(
                authentication.getName() + "\0" + requireKey(creationKey));
        String fingerprint = key == null ? null : DigestUtils.sha256Hex(objectMapper
                .writer(tools.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
                .writeValueAsBytes(new TaskCreateRequest(request.name(), request.taskType(), request.cronExpression(),
                        values, request.maxRetries(), request.timeoutMs())));
        Optional<TaskView> previous = replay(key, fingerprint);
        if (previous.isPresent()) return previous.get();
        try {
            return numbers.create(BusinessNumbers.Series.TASK, Domain.platform(), claim -> {
                var existing = replay(key, fingerprint);
                if (existing.isPresent()) return existing.get();
                if (definitions.findByName(request.name().trim()).isPresent())
                    return replay(key, fingerprint).orElseThrow(() ->
                            SummerException.withMessage(TaskReturnCode.CONFLICT, "Task name already exists"));
                var assigned = claim.get();
                var task = new TaskDefinitionEntity(assigned.id(), request.name().trim(),
                        request.taskType().trim(), request.cronExpression().trim(), serialized,
                        retries(request.maxRetries()), timeout(request.timeoutMs()));
                task.identify(assigned.businessCode(), key, fingerprint);
                definitions.saveAndFlush(task);
                schedule(task);
                TaskView result = view(task);
                audit.recordResourceSuccess("task:" + assigned.id(), "TASK_CREATED", requestId, authentication);
                return result;
            });
        } catch (DataIntegrityViolationException conflict) {
            // A competing request may have committed while we were preparing the numbers.
            return replay(key, fingerprint).orElseThrow(() -> conflict);
        }
    }

    private Optional<TaskView> replay(String key, String fingerprint) {
        if (key == null) return Optional.empty();
        return definitions.findByCreationKey(key).map(task -> {
            if (!fingerprint.equals(task.creationFingerprint()))
                throw SummerException.withMessage(CommonReturnCode.IDEMPOTENCY_CONFLICT,
                        "Idempotency-Key was already used for another task");
            return view(task);
        });
    }

    @Transactional
    TaskView update(String taskId, TaskUpdateRequest request, String ifMatch, String requestId,
                    org.springframework.security.core.Authentication authentication) {
        TaskDefinitionEntity task = require(taskId); etag(task, ifMatch);
        if (request == null) throw SummerException.withMessage(TaskReturnCode.INVALID, "Task update is required");
        String name = request.name() == null ? task.name() : request.name().trim();
        String cron = request.cronExpression() == null ? task.cronExpression() : request.cronExpression().trim();
        if (name.isBlank() || name.length() > 200 || cron.length() > 120 || !CronExpression.isValidExpression(cron)) throw SummerException.withMessage(TaskReturnCode.INVALID, "Task name or cron expression is invalid");
        int maxRetries = request.maxRetries() == null ? task.maxRetries() : request.maxRetries();
        if (maxRetries < 0 || maxRetries > 10) throw SummerException.withMessage(TaskReturnCode.INVALID, "maxRetries must be between 0 and 10");
        long timeoutMs = request.timeoutMs() == null ? task.timeoutMs() : timeout(request.timeoutMs());
        preview(cron);
        var values = registry.normalize(task.taskType(),
                request.parameters() == null ? parameters(task.parametersJson()) : request.parameters());
        task.update(name, cron, json(values), maxRetries, timeoutMs);
        definitions.saveAndFlush(task);
        if (task.status() == TaskStatus.ACTIVE) reschedule(task);
        TaskView result = view(task);
        audit.recordResourceSuccess("task:" + taskId, "TASK_UPDATED", requestId, authentication);
        return result;
    }

    @Transactional
    TaskView setStatus(String taskId, TaskStatus status, String ifMatch, String requestId,
                       org.springframework.security.core.Authentication authentication) {
        TaskDefinitionEntity task = require(taskId); etag(task, ifMatch); task.status(status);
        if (status == TaskStatus.ACTIVE) registry.normalize(task.taskType(), parameters(task.parametersJson()));
        definitions.saveAndFlush(task);
        try {
            if (status == TaskStatus.PAUSED) scheduler.deleteJob(jobKey(task));
            else { reschedule(task); scheduler.resumeJob(jobKey(task)); }
        }
        catch (SchedulerException exception) { throw SummerException.withMessage(TaskReturnCode.CONFLICT, "Task scheduler unavailable", exception); }
        TaskView result = view(task);
        audit.recordResourceSuccess("task:" + taskId, status == TaskStatus.PAUSED ? "TASK_PAUSED" : "TASK_RESUMED", requestId, authentication);
        return result;
    }

    @Transactional(readOnly = true)
    TaskExecutionPage executions(String taskId) {
        require(taskId);
        List<TaskExecutionView> values = executions.findAllByTaskIdOrderByStartedAtDesc(taskId).stream().map(this::executionView).toList();
        return new TaskExecutionPage(values, values.size());
    }

    void trigger(String taskId, String idempotencyKey, String requestId, org.springframework.security.core.Authentication authentication) {
        TaskDefinitionEntity task = require(taskId);
        if (task.status() != TaskStatus.ACTIVE) throw SummerException.withMessage(TaskReturnCode.CONFLICT, "Paused task cannot be triggered");
        registry.normalize(task.taskType(), parameters(task.parametersJson()));
        String key = requireKey(idempotencyKey);
        String fingerprint = fingerprint(taskId);
        var prior = triggerReceipts.findByIdempotencyKey(key);
        if (prior.isPresent()) {
            if (!prior.get().fingerprint().equals(fingerprint) || !prior.get().taskId().equals(taskId))
                throw SummerException.withMessage(CommonReturnCode.IDEMPOTENCY_CONFLICT, "Idempotency-Key was already used for another task trigger");
            dispatchReserved(task, key, requestId, authentication);
            return;
        }
        try { triggerReceipts.saveAndFlush(new TaskTriggerReceiptEntity(UUID.randomUUID().toString(), taskId, key, fingerprint)); }
        catch (DataIntegrityViolationException duplicate) {
            var replay = triggerReceipts.findByIdempotencyKey(key).orElseThrow(() -> duplicate);
            if (!replay.taskId().equals(taskId) || !replay.fingerprint().equals(fingerprint)) throw SummerException.withMessage(CommonReturnCode.IDEMPOTENCY_CONFLICT, "Idempotency-Key was already used for another task trigger");
            dispatchReserved(task, key, requestId, authentication);
            return;
        }
        dispatchReserved(task, key, requestId, authentication);
    }

    void dispatchPendingTriggers() {
        for (TaskTriggerReceiptEntity receipt : triggerReceipts.findPending(TaskStatus.ACTIVE,
                org.springframework.data.domain.PageRequest.of(0, 100))) {
            definitions.findById(receipt.taskId()).filter(task -> task.status() == TaskStatus.ACTIVE && registry.supports(task.taskType())).ifPresent(task -> {
                try { dispatchReserved(task, receipt.idempotencyKey(), "task-trigger-recovery", null); }
                catch (SummerException unavailable) {
                    if (unavailable.returnCode() != TaskReturnCode.CONFLICT) throw unavailable;
                    // Keep the durable reservation for the next attempt.
                }
            });
        }
    }

    private void dispatchReserved(TaskDefinitionEntity task, String key, String requestId,
                                  org.springframework.security.core.Authentication authentication) {
        if (executions.findByTaskIdAndIdempotencyKey(task.taskId(), key).isPresent()) return;
        try {
            scheduler.scheduleJob(TriggerBuilder.newTrigger()
                    .withIdentity("manual-" + fingerprint(key), GROUP)
                    .forJob(jobKey(task)).usingJobData("idempotencyKey", key).startNow().build());
        }
        catch (ObjectAlreadyExistsException alreadyQueued) { return; }
        catch (SchedulerException exception) { throw SummerException.withMessage(TaskReturnCode.CONFLICT, "Task scheduler unavailable", exception); }
        audit.recordResourceSuccess("task:" + task.taskId(), "TASK_TRIGGERED", requestId, authentication);
    }

    List<TrustedTaskTypeView> types() { return registry.types(); }

    Map<String, Object> preview(String expression) {
        try {
            if (expression != null && expression.length() <= 120) {
                var cron = new CronExpression(expression.trim());
                var times = new ArrayList<java.time.Instant>();
                Date next = new Date();
                for (int i = 0; i < 5; i++) {
                    next = cron.getNextValidTimeAfter(next);
                    if (next == null) break;
                    times.add(next.toInstant());
                }
                if (!times.isEmpty()) return Map.of("times", times, "timeZone", cron.getTimeZone().getID());
            }
        } catch (java.text.ParseException | IllegalArgumentException ignored) {
            // Also reject schedules with no possible future occurrence.
        }
        throw SummerException.withMessage(TaskReturnCode.INVALID, "Cron expression is invalid");
    }

    private static int retries(Integer value) { int n = value == null ? 0 : value; if (n < 0 || n > 10) throw SummerException.withMessage(TaskReturnCode.INVALID, "maxRetries must be between 0 and 10"); return n; }
    private static long timeout(Long value) { long n = value == null ? 30_000L : value; if (n < 1_000L || n > 300_000L) throw SummerException.withMessage(TaskReturnCode.INVALID, "timeoutMs must be between 1000 and 300000"); return n; }
    private static String requireKey(String value) { IdempotencyKey.require(value, 255); return value.trim(); }
    private static String fingerprint(String taskId) { return DigestUtils.sha256Hex(taskId); }
    private String json(Map<String, Object> parameters) {
        try {
            var bytes = objectMapper.writeValueAsBytes(parameters);
            if (bytes.length > 65535) throw SummerException.withMessage(TaskReturnCode.INVALID, "Task parameters too large");
            return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        } catch (JacksonException e) {
            throw SummerException.withMessage(TaskReturnCode.INVALID, "Task parameters are invalid", e);
        }
    }
    private TaskDefinitionEntity require(String taskId) { return definitions.findById(taskId).orElseThrow(() -> SummerException.withMessage(CommonReturnCode.NOT_FOUND, "Task not found")); }
    private static void etag(TaskDefinitionEntity task, String header) { if (header == null || !header.equals("\"" + task.version() + "\"")) throw SummerException.withMessage(SampleTransportReturnCode.PRECONDITION_FAILED, "The task was changed by another request"); }
    private TaskView view(TaskDefinitionEntity task) {
        return view(task, registry.catalog().get(task.taskType()), List.of());
    }

    private TaskView view(TaskDefinitionEntity t, TrustedTaskRegistry.Binding binding, List<TaskRunSummary> recent) {
        boolean available = TrustedTaskRegistry.available(binding);
        java.time.Instant next = null;
        if (available && t.status() == TaskStatus.ACTIVE) {
            try {
                var trigger = scheduler.getTrigger(triggerKey(t));
                if (trigger != null && trigger.getNextFireTime() != null) next = trigger.getNextFireTime().toInstant();
            } catch (SchedulerException ignored) {
                // Keep the definition and execution history accessible during scheduler outages.
            }
        }
        var type = binding == null ? null : binding.view();
        return new TaskView(t.taskId(), t.name(), t.taskType(), t.cronExpression(),
                parameters(t.parametersJson()), t.maxRetries(), t.timeoutMs(), t.status().name(), t.version(),
                t.createdAt(), t.updatedAt(), t.businessCode(), type == null ? null : type.name(),
                type == null ? null : type.pluginName(), available, next, recent);
    }
    @SuppressWarnings("unchecked") private Map<String, Object> parameters(String json) { if (json == null || json.isBlank()) return Map.of(); try { Map<String,Object> m = objectMapper.readValue(json, Map.class); return m == null ? Map.of() : Map.copyOf(m); } catch (RuntimeException ignored) { return Map.of(); } }
    private TaskExecutionView executionView(TaskExecutionEntity e) { return new TaskExecutionView(e.executionId(), e.taskId(), e.fireInstanceId(), e.status().name(), e.attempt(), e.startedAt(), e.finishedAt(), e.failureCode(), e.idempotencyKey(), e.recoveryCount() > 0, attempts.findAllByExecutionIdOrderByAttemptAsc(e.executionId()).stream().map(a -> new TaskAttemptView(a.attempt(), a.status().name(), a.startedAt(), a.finishedAt(), a.failureCode(), a.nodeId())).toList(), e.businessCode()); }
    private JobKey jobKey(TaskDefinitionEntity task) { return new JobKey("task-" + task.taskId(), GROUP); }
    private TriggerKey triggerKey(TaskDefinitionEntity task) { return new TriggerKey("trigger-" + task.taskId(), GROUP); }
    private void scheduleExisting(TaskDefinitionEntity task) throws SchedulerException {
        if (!scheduler.checkExists(jobKey(task))) schedule(task);
        else enableRecovery(task);
    }
    private void enableRecovery(TaskDefinitionEntity task) throws SchedulerException {
        JobDetail stored = scheduler.getJobDetail(jobKey(task));
        if (stored != null && !stored.requestsRecovery()) scheduler.addJob(stored.getJobBuilder().requestRecovery().build(), true);
    }
    private void schedule(TaskDefinitionEntity task) { try { JobDetail job = JobBuilder.newJob(QuartzTaskJob.class).withIdentity(jobKey(task)).usingJobData("taskId", task.taskId()).storeDurably().requestRecovery().build(); CronTrigger trigger = TriggerBuilder.newTrigger().withIdentity(triggerKey(task)).forJob(job).withSchedule(CronScheduleBuilder.cronSchedule(task.cronExpression()).withMisfireHandlingInstructionDoNothing()).build(); scheduler.scheduleJob(job, trigger); } catch (ObjectAlreadyExistsException ignored) { reschedule(task); } catch (SchedulerException exception) { throw SummerException.withMessage(TaskReturnCode.CONFLICT, "Task scheduler unavailable", exception); } }
    private void reschedule(TaskDefinitionEntity task) { try { if (!scheduler.checkExists(jobKey(task))) { schedule(task); return; } scheduler.rescheduleJob(triggerKey(task), TriggerBuilder.newTrigger().withIdentity(triggerKey(task)).forJob(jobKey(task)).withSchedule(CronScheduleBuilder.cronSchedule(task.cronExpression()).withMisfireHandlingInstructionDoNothing()).build()); } catch (SchedulerException exception) { throw SummerException.withMessage(TaskReturnCode.CONFLICT, "Task scheduler unavailable", exception); } }
}
