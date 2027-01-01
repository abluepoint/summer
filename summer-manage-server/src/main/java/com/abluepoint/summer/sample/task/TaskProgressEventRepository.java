package com.abluepoint.summer.sample.task;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

interface TaskProgressEventRepository extends JpaRepository<TaskProgressEventEntity, Long> {
    List<TaskProgressEventEntity> findTop501ByTaskIdOrderByEventIdDesc(String taskId);
    List<TaskProgressEventEntity> findAllByTaskIdOrderByEventIdAsc(String taskId);
    List<TaskProgressEventEntity> findTop500ByTaskIdAndEventIdGreaterThanOrderByEventIdAsc(
            String taskId, Long eventId);
}
