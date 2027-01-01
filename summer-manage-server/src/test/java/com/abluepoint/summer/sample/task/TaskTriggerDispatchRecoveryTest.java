package com.abluepoint.summer.sample.task;

import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.sample.customer.CustomerAuditService;
import org.junit.jupiter.api.Test;
import org.quartz.*;
import tools.jackson.databind.ObjectMapper;
import java.util.Optional;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class TaskTriggerDispatchRecoveryTest {
    @Test
    void pendingRecoveryKeepsASchedulerConflictForTheNextAttempt() throws Exception {
        var fixture = pending();
        doThrow(new SchedulerException("scheduler outage")).doReturn(new java.util.Date())
                .when(fixture.scheduler()).scheduleJob(any(Trigger.class));
        assertThatCode(fixture.service()::dispatchPendingTriggers).doesNotThrowAnyException();
        fixture.service().dispatchPendingTriggers();
        verify(fixture.scheduler(), times(2)).scheduleJob(any(Trigger.class));
        verify(fixture.audit(), times(1)).recordResourceSuccess(anyString(), eq("TASK_TRIGGERED"), anyString(), isNull());
    }

    @Test
    void pendingRecoveryPropagatesAnUnrelatedBusinessRejection() {
        var fixture = pending();
        var denied = new SummerException(CommonReturnCode.FORBIDDEN);
        doThrow(denied).when(fixture.audit()).recordResourceSuccess(anyString(), eq("TASK_TRIGGERED"), anyString(), isNull());
        assertThatThrownBy(fixture.service()::dispatchPendingTriggers).isSameAs(denied);
    }

    private Pending pending() {
        var definitions = mock(TaskDefinitionRepository.class);
        var executions = mock(TaskExecutionRepository.class);
        var receipts = mock(TaskTriggerReceiptRepository.class);
        var scheduler = mock(Scheduler.class);
        var audit = mock(CustomerAuditService.class);
        var task = new TaskDefinitionEntity("task", "dispatch", "system.noop", "0 0 0 1 1 ? 2099", "{}", 0);
        when(definitions.findById("task")).thenReturn(Optional.of(task));
        when(receipts.findPending(eq(TaskStatus.ACTIVE), any()))
                .thenReturn(List.of(new TaskTriggerReceiptEntity("receipt", "task", "retry-key", "fingerprint")));
        var service = new TaskSchedulerService(definitions, executions, mock(TaskAttemptRepository.class), receipts,
                new TrustedTaskRegistry(List.of(TestTaskHandlers.fixture("system.noop")), mock(com.abluepoint.summer.sample.resource.PluginPublications.class)), scheduler, new ObjectMapper(), audit, mock(com.abluepoint.summer.sample.numbering.BusinessNumbers.class));
        return new Pending(service, scheduler, audit);
    }

    private record Pending(TaskSchedulerService service, Scheduler scheduler, CustomerAuditService audit) {}

    @Test
    void retryingAReservedTriggerAfterSchedulerFailureDispatchesItAgain() throws Exception {
        var definitions = mock(TaskDefinitionRepository.class);
        var executions = mock(TaskExecutionRepository.class);
        var receipts = mock(TaskTriggerReceiptRepository.class);
        var scheduler = mock(Scheduler.class);
        var task = new TaskDefinitionEntity("task", "dispatch", "system.noop", "0 0 0 1 1 ? 2099", "{}", 0);
        when(definitions.findById("task")).thenReturn(Optional.of(task));
        String fingerprint = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest("task".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        when(receipts.findByIdempotencyKey("retry-key")).thenReturn(Optional.empty(),
                Optional.of(new TaskTriggerReceiptEntity("receipt", "task", "retry-key", fingerprint)));
        doThrow(new SchedulerException("test scheduler outage")).doReturn(new java.util.Date())
                .when(scheduler).scheduleJob(any(Trigger.class));
        var service = new TaskSchedulerService(definitions, executions, mock(TaskAttemptRepository.class), receipts,
                new TrustedTaskRegistry(List.of(TestTaskHandlers.fixture("system.noop")), mock(com.abluepoint.summer.sample.resource.PluginPublications.class)), scheduler, new ObjectMapper(), mock(CustomerAuditService.class), mock(com.abluepoint.summer.sample.numbering.BusinessNumbers.class));
        assertThatThrownBy(() -> service.trigger("task", "retry-key", "request", null))
                .isInstanceOfSatisfying(SummerException.class, failure ->
                        org.assertj.core.api.Assertions.assertThat(failure.returnCode()).isSameAs(TaskReturnCode.CONFLICT));
        service.trigger("task", "retry-key", "request", null);
        verify(scheduler, times(2)).scheduleJob(any(Trigger.class));
        verify(receipts, times(1)).saveAndFlush(any());
    }
}
