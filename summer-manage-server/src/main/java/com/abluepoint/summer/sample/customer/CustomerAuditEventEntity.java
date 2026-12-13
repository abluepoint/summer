package com.abluepoint.summer.sample.customer;

import com.abluepoint.summer.sample.node.ServiceNode;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.time.Instant;

/** Append-only operation log shared by MVC handlers and application services. */
@Entity
@Table(name = "summer_op_log")
class CustomerAuditEventEntity {
    @Id
    @Column(name = "event_id", nullable = false, updatable = false, length = 36)
    private String eventId;
    @Column(name = "tenant_id", nullable = false, updatable = false, length = 80)
    private String tenantId;
    @Column(name = "organization_id", updatable = false, length = 80)
    private String organizationId;
    @Column(name = "principal", nullable = false, updatable = false, length = 200)
    private String principal;
    @Column(name = "resource", nullable = false, updatable = false, length = 240)
    private String resource;
    @Column(name = "action", nullable = false, updatable = false, length = 80)
    private String action;
    @Column(name = "table_name", updatable = false, length = 64)
    private String tableName;
    @Column(name = "field_name", updatable = false, length = 64)
    private String fieldName;
    @Column(name = "result", nullable = false, updatable = false, length = 40)
    private String result;
    @Column(name = "request_id", updatable = false, length = 128)
    private String requestId;
    @Column(name = "trace_id", updatable = false, length = 32)
    private String traceId;
    @Column(name = "detail_json", updatable = false, columnDefinition = "text")
    private String detailJson;
    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;
    @Column(name = "service_name", updatable = false, length = 128)
    private String serviceName;
    @Column(name = "server_ip", updatable = false, length = 64)
    private String serverIp;
    @Column(name = "server_port", updatable = false)
    private Integer serverPort;

    protected CustomerAuditEventEntity() {
    }

    CustomerAuditEventEntity(String eventId, String tenantId, String organizationId, String principal,
                             String resource, String action, String result, String requestId,
                             String traceId, String detailJson, Instant occurredAt, ServiceNode node) {
        this.eventId = eventId;
        this.tenantId = tenantId;
        this.organizationId = organizationId;
        this.principal = principal;
        this.resource = resource;
        this.action = action;
        this.result = result;
        this.requestId = requestId;
        this.traceId = traceId;
        this.detailJson = detailJson;
        this.occurredAt = occurredAt;
        this.serviceName = node.serviceName();
        this.serverIp = node.serverIp();
        this.serverPort = node.serverPort();
    }

    CustomerAuditEventEntity target(String table, String field) {
        this.tableName = table;
        this.fieldName = field;
        return this;
    }

    @PreUpdate
    void rejectUpdate() {
        throw new IllegalStateException("Customer audit events are append-only");
    }

    String eventId() { return eventId; }
    String tenantId() { return tenantId; }
    String organizationId() { return organizationId; }
    String principal() { return principal; }
    String resource() { return resource; }
    String action() { return action; }
    String result() { return result; }
    String requestId() { return requestId; }
    String traceId() { return traceId; }
    String detailJson() { return detailJson; }
    Instant occurredAt() { return occurredAt; }
}
