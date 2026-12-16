package com.abluepoint.summer.sample.authorization;

import com.abluepoint.summer.sample.cache.VersionedTwoLevelCache;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
class AuthorizationChangeEventDeliveryService {
    private static final int MAX_ATTEMPTS = 3;
    private final AuthorizationChangeEventOutboxRepository repository;
    private final StringRedisTemplate redis;
    private final VersionedTwoLevelCache cache;
    private final tools.jackson.databind.ObjectMapper json;

    AuthorizationChangeEventDeliveryService(AuthorizationChangeEventOutboxRepository repository, StringRedisTemplate redis,
                                             VersionedTwoLevelCache cache, tools.jackson.databind.ObjectMapper json) {
        this.repository = repository; this.redis = redis; this.cache = cache; this.json = json;
    }

    @Transactional
    int publishDue(Instant now, int limit) {
        if (limit <= 0) throw new IllegalArgumentException("limit must be positive");
        List<AuthorizationChangeEventOutboxEntity> due = repository.findTop100ByStatusAndNextAttemptAtLessThanEqualOrderByCreatedAtAsc(
                AuthorizationChangeEventStatus.PENDING, now).stream().limit(limit).toList();
        due.forEach(event -> publishOne(event, now));
        return due.size();
    }

    @Transactional
    void publishOne(AuthorizationChangeEventOutboxEntity event, Instant now) {
        try {
            var payload = json.readValue(event.payloadJson(), Map.class);
            var owner = AuthorizationChangeEventService.storedDomain(event.domainKey());
            if (!(payload.get("enterpriseId") instanceof String compatibilityKey)
                    || compatibilityKey.isBlank()
                    || (owner == null ? !compatibilityKey.equals(event.domainKey())
                        : !(owner.equals(AuthorizationChangeEventService.storedDomain(compatibilityKey))
                            || "TENANT".equals(owner.kind()) && compatibilityKey.equals(owner.id())))
                    || payload.get("domainKey") != null
                        && !(owner == null ? "".equals(payload.get("domainKey")) :
                            owner.equals(AuthorizationChangeEventService.storedDomain(payload.get("domainKey").toString())))
                    || payload.get("tenantId") != null && (owner == null || !"TENANT".equals(owner.kind())
                        || !owner.id().equals(payload.get("tenantId"))))
                throw com.abluepoint.summer.common.error.SummerException.withMessage(
                        com.abluepoint.summer.sample.authorization.domain.permission.PermissionReturnCode.INVALID,
                        "Invalid authorization event attribution");
            Map<String, String> values = new LinkedHashMap<>();
            values.put("eventId", event.eventId()); values.put("enterpriseId", compatibilityKey);
            if (owner != null) values.put("domainKey", owner.key());
            if (owner != null && "TENANT".equals(owner.kind())) values.put("tenantId", owner.id());
            values.put("resourceType", event.resourceType()); values.put("resourceId", event.resourceId());
            values.put("eventType", event.eventType()); values.put("version", Long.toString(event.resourceVersion()));
            values.put("requestId", event.requestId() == null ? "" : event.requestId());
            redis.opsForStream().add(StreamRecords.newRecord().ofMap(values).withStreamKey(AuthorizationChangeEventService.STREAM));
            cache.evictLocal(compatibilityKey, "authorization");
            if (owner != null && !owner.key().equals(compatibilityKey))
                cache.evictLocal(owner.key(), "authorization");
            event.markPublished(now);
        } catch (RuntimeException exception) {
            if (event.attempts() + 1 >= MAX_ATTEMPTS) event.markDeadLetter("redis_delivery_failed");
            else event.markRetry(now.plus(Duration.ofSeconds(5L << event.attempts())), "redis_delivery_failed");
        }
        repository.saveAndFlush(event);
    }
}
