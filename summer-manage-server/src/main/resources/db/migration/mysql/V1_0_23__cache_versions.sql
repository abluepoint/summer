-- Coalesced invalidation outbox. Only digests of scoped keys are persisted.
CREATE TABLE summer_cache_version (
    tag_id CHAR(64) NOT NULL,
    cache_namespace CHAR(64) NOT NULL,
    revision BIGINT NOT NULL,
    delivered_revision BIGINT NOT NULL,
    changed_at_ms BIGINT NOT NULL,
    pending BOOLEAN NOT NULL,
    PRIMARY KEY (tag_id),
    INDEX idx_summer_cache_changed (cache_namespace,pending,changed_at_ms,tag_id)
);
