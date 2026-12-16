package com.abluepoint.summer.sample.task;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "summer_task_progress_event")
class TaskProgressEventEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "event_id", nullable = false, updatable = false)
    private Long eventId;
    @Column(name = "tenant_id", nullable = false, updatable = false, length = 64)
    private String tenantId;
    @Column(name = "task_id", nullable = false, updatable = false, length = 36)
    private String taskId;
    @Column(name = "execution_id", nullable = false, updatable = false, length = 36)
    private String executionId;
    @Column(name = "event_type", nullable = false, updatable = false, length = 64)
    private String eventType;
    @Column(name = "payload_json", nullable = false, updatable = false, columnDefinition = "text")
    private String payloadJson;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected TaskProgressEventEntity() {}

    TaskProgressEventEntity(String tenantId, String taskId, String executionId,
                            String eventType, String payloadJson) {
        this.tenantId = tenantId;
        this.taskId = taskId;
        this.executionId = executionId;
        this.eventType = eventType;
        this.payloadJson = payloadJson;
        this.createdAt = Instant.now();
    }

    Long eventId() { return eventId; }
    String tenantId() { return tenantId; }
    String taskId() { return taskId; }
    String executionId() { return executionId; }
    String eventType() { return eventType; }
    String payloadJson() { return payloadJson; }
    Instant createdAt() { return createdAt; }
}
