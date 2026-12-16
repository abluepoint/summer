package com.abluepoint.summer.sample.realtime;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

interface RealtimeMessageRepository extends JpaRepository<RealtimeMessageEntity, String> {
    Optional<RealtimeMessageEntity> findByTenantIdAndSenderAndClientMessageId(String tenantId, String sender, String clientMessageId);
    Optional<RealtimeMessageEntity> findFirstByTenantIdOrderBySequenceDesc(String tenantId);
    List<RealtimeMessageEntity> findTop500ByTenantIdAndSequenceGreaterThanOrderBySequenceAsc(String tenantId, long sequence);
    List<RealtimeMessageEntity> findTop500ByTenantIdOrderBySequenceAsc(String tenantId);
}
