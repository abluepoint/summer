package com.abluepoint.summer.sample.customer;

import com.abluepoint.summer.common.response.ResponseOutcome;
import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;

import com.abluepoint.summer.sample.node.ServiceNode;
import io.opentelemetry.api.trace.Span;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class CustomerAuditService {
    static final String TENANT_ID = Domain.platform().id();
    // Before customer/tenant separation these platform operations used the demo tenant.
    private static final String HISTORICAL_SAMPLE = "ent-acme";
    private static final List<String> PLATFORM_RESOURCES = List.of("customer:", "system-parameter:", "plugin:", "security:", "dictionary:", "task:");
    private final CustomerAuditEventRepository repository;
    private final ObjectMapper objectMapper;
    private final AuditOrganizationContext organizationContext;
    private final ServiceNode node;

    CustomerAuditService(CustomerAuditEventRepository repository, ObjectMapper objectMapper,
                         AuditOrganizationContext organizationContext, ServiceNode node) {
        this.node = node;
        this.repository = repository;
        this.objectMapper = objectMapper;
        this.organizationContext = organizationContext;
    }

    @Transactional
    public void recordSuccess(String username, String action, String requestId, Authentication authentication) {
        recordResource("customer:" + username, action, "SUCCESS", requestId, authentication, Map.of());
    }

    @Transactional
    public void recordResourceSuccess(String resource, String action, String requestId,
                                      Authentication authentication) {
        recordResource(resource, action, "SUCCESS", requestId, authentication, Map.of());
    }

    @Transactional
    public void recordResourceFailure(String resource, String action, String requestId,
                                      Authentication authentication, String reason) {
        recordResource(resource, action, "FAILURE", requestId, authentication,
                Map.of("reason", reason == null ? "operation_failed" : reason));
    }

    @Transactional
    public void recordTenantResourceSuccess(String tenant, String resource, String action, String requestId,
                                            Authentication authentication) {
        recordResource(tenant, resource, action, "SUCCESS", requestId, authentication, Map.of());
    }

    /** Acknowledgement can be lost after commit. The business database owns the stable event ID. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordPluginWrite(com.abluepoint.summer.plugin.spring.api.PluginJournal.Event event) {
        String resource = "plugin-operation:" + event.pluginId() + "/" + event.operation();
        String detail = serialize(Map.of("pluginId", event.pluginId(), "version", event.version(),
                "installation", event.installation(), "revision", event.revision(), "operation", event.operation()));
        var prior = repository.findById(event.eventId());
        if (prior.isPresent()) {
            var row = prior.get();
            if (!event.tenant().equals(row.tenantId()) || !event.actor().equals(row.principal())
                    || !resource.equals(row.resource()) || !event.requestId().equals(row.requestId())
                    || !event.outcome().equals(row.result()) || !"PLUGIN_BUSINESS_WRITE".equals(row.action())
                    || !parse(detail).equals(parse(row.detailJson())))
                throw new IllegalStateException("Plugin audit event identity mismatch");
            return;
        }
        repository.saveAndFlush(new CustomerAuditEventEntity(event.eventId(), event.tenant(), null, event.actor(),
                resource, "PLUGIN_BUSINESS_WRITE", event.outcome(), event.requestId(), currentTraceId(),
                detail, event.time(), node));
    }

    public record Operation(String eventId, String table, String field, String resource,
                            String action, String requestId, Domain domain, Authentication actor) {}

    @Transactional
    public void recordOperation(Operation op, int status, long durationMs, ResponseOutcome outcome) {
        var detail = new java.util.LinkedHashMap<String, Object>();
        detail.put("status", status);
        detail.put("durationMs", durationMs);
        if (outcome != null) {
            detail.put("returnCode", outcome.returnCode());
            if (outcome.messageKey() != null) detail.put("messageKey", outcome.messageKey());
            detail.put("recoveryAction", outcome.recoveryAction().name());
        }
        var event = event(op.eventId(), op.domain().id(), op.resource(), op.action(),
                status < 400 ? "SUCCESS" : "FAILURE", op.requestId(), op.actor(),
                detail);
        repository.save(event.target(op.table(), op.field()));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordFailure(String username, String action, String requestId, Authentication authentication, String reason) {
        // Reasons are intentionally bounded and contain no request body or database details.
        recordResource("customer:" + username, action, "FAILURE", requestId, authentication,
                Map.of("reason", reason == null ? "operation_failed" : reason));
    }

    @Transactional
    public void recordDictionarySuccess(String code, String action, String requestId, Authentication authentication) {
        recordResource("dictionary:" + code, action, "SUCCESS", requestId, authentication, Map.of());
    }

    @Transactional(readOnly = true)
    CustomerAuditPage search(CustomerAuditQuery query, Pageable pageable) {
        Page<CustomerAuditEventEntity> page = repository.findAll(specification(query), pageable);
        return new CustomerAuditPage(page.getContent().stream().map(this::view).toList(),
                page.getNumber(), page.getSize(), page.getTotalElements(), page.getTotalPages());
    }

    @Transactional(readOnly = true)
    String export(CustomerAuditQuery query) {
        Page<CustomerAuditEventEntity> page = repository.findAll(specification(query),
                org.springframework.data.domain.PageRequest.of(0, 1000,
                        org.springframework.data.domain.Sort.by(org.springframework.data.domain.Sort.Direction.DESC, "occurredAt")));
        StringBuilder csv = new StringBuilder("eventId,tenantId,organizationId,principal,resource,action,result,requestId,occurredAt\n");
        for (CustomerAuditEventEntity event : page.getContent()) {
            csv.append(String.join(",", csvValue(event.eventId()), csvValue(event.tenantId()),
                    csvValue(event.organizationId()), csvValue(event.principal()), csvValue(event.resource()),
                    csvValue(event.action()), csvValue(event.result()), csvValue(event.requestId()),
                    csvValue(event.occurredAt()))).append('\n');
        }
        return csv.toString();
    }

    private Specification<CustomerAuditEventEntity> specification(CustomerAuditQuery query) {
        return (root, ignored, criteria) -> {
            List<Predicate> predicates = new ArrayList<>();
            var resources = PLATFORM_RESOURCES.stream()
                    .map(prefix -> criteria.like(root.get("resource"), prefix + "%"))
                    .toArray(Predicate[]::new);
            predicates.add(criteria.or(criteria.equal(root.get("tenantId"), HISTORICAL_SAMPLE),
                    criteria.and(criteria.equal(root.get("tenantId"), TENANT_ID), criteria.or(resources))));
            if (present(query.principal())) predicates.add(criteria.equal(root.get("principal"), query.principal()));
            if (present(query.resource())) predicates.add(criteria.equal(root.get("resource"), query.resource()));
            if (present(query.action())) predicates.add(criteria.equal(root.get("action"), query.action()));
            if (present(query.result())) predicates.add(criteria.equal(root.get("result"), query.result()));
            if (present(query.requestId())) predicates.add(criteria.equal(root.get("requestId"), query.requestId()));
            if (query.from() != null) predicates.add(criteria.greaterThanOrEqualTo(root.get("occurredAt"), query.from()));
            if (query.to() != null) predicates.add(criteria.lessThanOrEqualTo(root.get("occurredAt"), query.to()));
            return criteria.and(predicates.toArray(Predicate[]::new));
        };
    }

    @Transactional(readOnly = true)
    CustomerAuditEventView find(String eventId) {
        return repository.findById(eventId).filter(event -> HISTORICAL_SAMPLE.equals(event.tenantId())
                        || Domain.platform().id().equals(event.tenantId())
                                && PLATFORM_RESOURCES.stream().anyMatch(event.resource()::startsWith))
                .map(this::view).orElseThrow(() -> SummerException.withMessage(CommonReturnCode.NOT_FOUND, "Audit event not found"));
    }

    private void recordResource(String resource, String action, String result, String requestId,
                                Authentication authentication, Map<String, Object> detail) {
        recordResource(TENANT_ID, resource, action, result, requestId, authentication, detail);
    }

    private void recordResource(String tenant, String resource, String action, String result, String requestId,
                                Authentication authentication, Map<String, Object> detail) {
        repository.save(event(UUID.randomUUID().toString(), tenant, resource, action, result,
                requestId, authentication, detail));
    }

    private CustomerAuditEventEntity event(String id, String tenant, String resource, String action,
                                            String result, String requestId, Authentication authentication,
                                            Map<String, Object> detail) {
        String principal = authentication == null || authentication.getName() == null
                ? "system" : authentication.getName();
        String organization = Domain.platform().id().equals(tenant) ? null : organizationContext.current(tenant, authentication);
        return new CustomerAuditEventEntity(id, tenant, organization, principal, resource, action, result,
                requestId, currentTraceId(), serialize(detail), Instant.now(), node);
    }

    private CustomerAuditEventView view(CustomerAuditEventEntity event) {
        return new CustomerAuditEventView(event.eventId(), event.tenantId(), event.organizationId(),
                event.principal(), event.resource(), event.action(), event.result(), event.requestId(), event.traceId(),
                parse(event.detailJson()), event.occurredAt());
    }

    private static String currentTraceId() {
        var context = Span.current().getSpanContext();
        return context.isValid() ? context.getTraceId() : null;
    }

    private String serialize(Map<String, Object> detail) {
        try {
            return objectMapper.writeValueAsString(detail == null ? Map.of() : detail);
        } catch (JacksonException exception) {
            throw new IllegalArgumentException("Audit detail cannot be serialized", exception);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parse(String detail) {
        if (!present(detail)) return Map.of();
        try {
            Map<String, Object> parsed = objectMapper.readValue(detail, Map.class);
            return parsed == null ? Map.of() : Map.copyOf(new LinkedHashMap<>(parsed));
        } catch (RuntimeException ignored) {
            return Map.of();
        }
    }

    private static boolean present(String value) { return value != null && !value.isBlank(); }

    private static String csvValue(Object value) {
        if (value == null) return "";
        return '"' + String.valueOf(value).replace("\"", "\"\"").replace("\r", " ").replace("\n", " ") + '"';
    }
}

record CustomerAuditQuery(String principal, String resource, String action, String result,
                          String requestId, Instant from, Instant to) {}

// Pending deletion in exception-unification task 15; no production consumers.
