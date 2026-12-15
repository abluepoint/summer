package com.abluepoint.summer.sample.operationlog;

import com.abluepoint.summer.common.response.ResponseOutcome;
import com.abluepoint.summer.mvc.request.ServletRequestIdAccessor;
import com.abluepoint.summer.sample.authorization.application.permission.ManagedConsumerAccess;
import com.abluepoint.summer.sample.customer.CustomerAuditService;
import com.abluepoint.summer.sample.persistence.UuidV7;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Resource;
import jakarta.servlet.http.HttpServletRequest;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

@Service
public final class OperationLog {
    private static final String ATTRIBUTE = OperationLog.class.getName() + ".pending";
    private final TransactionTemplate writes;
    private final InterfaceLogActions actions;
    private final CustomerAuditService audit;

    OperationLog(PlatformTransactionManager transactions, InterfaceLogActions actions, CustomerAuditService audit) {
        this.writes = new TransactionTemplate(transactions);
        this.actions = actions;
        this.audit = audit;
    }

    record Pending(CustomerAuditService.Operation operation, long started) {
        long durationMs() { return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started); }
    }

    void begin(HttpServletRequest request, InterfaceLogActions.Declaration log, String path) {
        var domain = request.getAttribute(ManagedConsumerAccess.DOMAIN_ATTRIBUTE) instanceof Domain current
                ? current : Domain.platform();
        String id = request.getAttribute(ManagedConsumerAccess.DECISION_RESOURCE_ATTRIBUTE) instanceof Resource resource
                ? resource.id() : null;
        String method = request.getMethod();
        var op = new CustomerAuditService.Operation(UuidV7.next(), log.table(), log.field(),
                bounded(method + " " + path, 240), actions.resolve(id, method, path),
                ServletRequestIdAccessor.requestId(request), domain, SecurityContextHolder.getContext().getAuthentication());
        request.setAttribute(ATTRIBUTE, new Pending(op, System.nanoTime()));
    }

    /**
     * Bind the serial number as a value in the original, permission-scoped INSERT or UPDATE.
     * The annotation never supplies SQL. The transaction publishes both sides or neither.
     */
    public void write(String table, String field, Consumer<String> mutation) {
        var attributes = (ServletRequestAttributes) RequestContextHolder.currentRequestAttributes();
        var request = attributes.getRequest();
        if (!(request.getAttribute(ATTRIBUTE) instanceof Pending pending)
                || pending.operation().table() == null || !pending.operation().table().equals(table)
                || !pending.operation().field().equals(field))
            throw new IllegalStateException("Operation log target does not match the business write");
        writes.executeWithoutResult(tx -> {
            mutation.accept(pending.operation().eventId());
            audit.recordOperation(pending.operation(), attributes.getResponse().getStatus(), pending.durationMs(), ResponseOutcome.SUCCESS);
        });
        request.removeAttribute(ATTRIBUTE);
    }

    void finish(HttpServletRequest request, int status) {
        if (!(request.getAttribute(ATTRIBUTE) instanceof Pending pending)) return;
        request.removeAttribute(ATTRIBUTE);
        var outcome = ResponseOutcome.matching(request.getAttribute(ResponseOutcome.ATTRIBUTE), status < 400);
        audit.recordOperation(pending.operation(), status, pending.durationMs(), outcome);
    }

    static String bounded(String text, int limit) {
        return text.length() <= limit || text.codePointCount(0, text.length()) <= limit
                ? text : text.substring(0, text.offsetByCodePoints(0, limit));
    }
}
