package com.abluepoint.summer.sample.operationlog;

import com.abluepoint.summer.mvc.filter.RequestCorrelationFilter;
import com.abluepoint.summer.sample.authorization.application.permission.ManagedConsumerAccess;
import com.abluepoint.summer.sample.customer.CustomerAuditService;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import jakarta.servlet.DispatcherType;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OperationLogInterceptorTest {
    private final CustomerAuditService audit = mock(CustomerAuditService.class);
    private final InterfaceLogActions actions = mock(InterfaceLogActions.class);
    private final OperationLogInterceptor interceptor = new OperationLogInterceptor(new OperationLog(
            mock(org.springframework.transaction.PlatformTransactionManager.class), actions, audit));
    private final MockHttpServletRequest request = new MockHttpServletRequest("POST", "/items/private-value");
    private final MockHttpServletResponse response = new MockHttpServletResponse();

    @Logable(table = "items", field = "archive_log_id")
    static class Controller {
        void archive() {}

        @Logable(table = "items", field = "restore_log_id")
        void restore() {}

        @Logable
        void inspect() {}

        @Logable(table = "items")
        void incomplete() {}

        @Logable(field = "event_id")
        void missingTable() {}
    }

    private HandlerMethod begin(String method) throws Exception {
        var handler = new HandlerMethod(new Controller(), Controller.class.getDeclaredMethod(method));
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/items/{id}");
        request.setAttribute(RequestCorrelationFilter.REQUEST_ID_ATTRIBUTE, "operation-request");
        request.addHeader("X-Enterprise-Id", "foreign");
        when(actions.resolve(null, "POST", "/items/{id}")).thenReturn("CONFIGURED");
        interceptor.preHandle(request, response, handler);
        return handler;
    }

    @Test
    void classAnnotationUsesConfiguredActionAndAuthorizedTenantOnceOnAsyncCompletion() throws Exception {
        var tenant = Domain.enterprise("actual");
        request.setAttribute(ManagedConsumerAccess.DOMAIN_ATTRIBUTE, tenant);
        var handler = begin("archive");
        request.setDispatcherType(DispatcherType.ASYNC);
        interceptor.preHandle(request, response, handler);
        response.setStatus(204);
        interceptor.afterCompletion(request, response, handler, null);
        verify(audit).recordOperation(argThat(op -> op.domain().equals(tenant)
                && op.table().equals("items") && op.field().equals("archive_log_id")
                && op.resource().equals("POST /items/{id}") && op.action().equals("CONFIGURED")
                && op.requestId().equals("operation-request")), eq(204), anyLong(), any());
        verifyNoMoreInteractions(audit);
    }

    @Test
    void methodOverridesClassAndUnresolvedExceptionCannotBeRecordedAsSuccess() throws Exception {
        var handler = begin("restore");
        interceptor.afterCompletion(request, response, handler, new IllegalStateException("private detail"));
        verify(audit).recordOperation(argThat(op -> op.domain().equals(Domain.platform())
                && op.field().equals("restore_log_id") && op.action().equals("CONFIGURED")), eq(500), anyLong(), any());
        verifyNoMoreInteractions(audit);
    }

    @Test
    void bareMethodOptsOutOfClassLinkWithoutDisablingLogging() throws Exception {
        var handler = begin("inspect");
        interceptor.afterCompletion(request, response, handler, null);
        verify(audit).recordOperation(argThat(op -> op.table() == null && op.field() == null
                && op.action().equals("CONFIGURED")), eq(200), anyLong(), any());
    }

    @Test
    void partialLinksAreInvalid() {
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> begin("incomplete"));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> begin("missingTable"));
        verifyNoInteractions(audit);
    }

    @Test
    void auditWriteFailurePreservesTheBusinessResponse() throws Exception {
        var handler = begin("archive");
        response.setStatus(409);
        var failure = com.abluepoint.summer.common.response.ApiResponse.failure(
                com.abluepoint.summer.sample.systemparameter.SystemParameterReturnCode.VERSION_CONFLICT);
        var outcome = com.abluepoint.summer.common.response.ResponseOutcome.of(failure);
        request.setAttribute(com.abluepoint.summer.common.response.ResponseOutcome.ATTRIBUTE, outcome);
        doThrow(new DataAccessResourceFailureException("private detail")).when(audit)
                .recordOperation(any(), anyInt(), anyLong(), any());
        interceptor.afterCompletion(request, response, handler, null);
        verify(audit).recordOperation(any(), eq(409), anyLong(), eq(outcome));
        assertEquals(409, response.getStatus());
    }
}
