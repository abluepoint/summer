package com.abluepoint.summer.sample.task;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

interface TaskProgressEventRepository extends JpaRepository<TaskProgressEventEntity, Long> {
    List<TaskProgressEventEntity> findTop501ByTenantIdAndTaskIdOrderByEventIdDesc(String tenantId, String taskId);
    List<TaskProgressEventEntity> findAllByTenantIdAndTaskIdOrderByEventIdAsc(String tenantId, String taskId);
    List<TaskProgressEventEntity> findTop500ByTenantIdAndTaskIdAndEventIdGreaterThanOrderByEventIdAsc(
            String tenantId, String taskId, Long eventId);
}
