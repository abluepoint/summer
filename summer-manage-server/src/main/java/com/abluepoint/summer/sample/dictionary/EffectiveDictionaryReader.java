package com.abluepoint.summer.sample.dictionary;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.authorization.BusinessDataScopes;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.util.Set;
import java.util.stream.Collectors;

/** One base snapshot boundary for management, public projection and override validation. */
@Service
class EffectiveDictionaryReader {
    private final DictionaryTypeRepository types;
    private final DictionaryVersionRepository versions;
    private final DictionaryItemRepository items;
    private final BusinessDataScopes scopes;
    private final ObjectMapper mapper;
    private final com.abluepoint.summer.cache.SummerCache cache;

    EffectiveDictionaryReader(DictionaryTypeRepository types, DictionaryVersionRepository versions,
                              DictionaryItemRepository items, BusinessDataScopes scopes, ObjectMapper mapper, com.abluepoint.summer.cache.SummerCache cache) {
        this.cache = cache;
        this.types = types;
        this.versions = versions;
        this.items = items;
        this.scopes = scopes;
        this.mapper = mapper;
    }

    Effective read(String tenant, String code, Authentication auth, boolean publicRead) {
        return scopes.read(tenant, "dictionaries", "read", auth, scope -> read(tenant, code, publicRead, scope));
    }

    Effective read(String tenant, String code, boolean publicRead, BusinessDataScopes.Filter scope) {
        var type = types.findScoped(code, scope).orElseThrow(EffectiveDictionaryReader::missing);
        if (!type.published() || type.publishedVersion() == null) {
            if (publicRead) throw missing();
            return new Effective(code, null, type.publishedVersion() == null ? 0 : type.publishedVersion(), Set.of(), scope.fingerprint(), type.effectiveRevision(), type.draftRevision());
        }
        // Current visibility and the selected revision are checked independently of the shared body.
        var identity = new com.abluepoint.summer.cache.CacheScope(
                com.abluepoint.summer.cache.CachePolicy.Scope.PLATFORM, "PLATFORM:" + tenant, null, null,
                type.id() + ":" + type.effectiveRevision() + ":" + type.publishedVersion());
        var snapshot = cache.get(identity, "dictionary-snapshot", code, DictionarySnapshot.class, () -> {
            var version = versions.findByTenantIdAndDictionaryCodeAndVersion(tenant, code, type.publishedVersion())
                    .orElseThrow(EffectiveDictionaryReader::missing);
            return mapper.readValue(version.snapshotJson(), DictionarySnapshot.class);
        });
        if (publicRead && (!snapshot.publicReadable() || !snapshot.enabled())) throw missing();
        Set<String> visible = items.findScoped(code, scope).stream().map(DictionaryItemEntity::value).collect(Collectors.toSet());
        return new Effective(code, snapshot, type.publishedVersion(), visible, scope.fingerprint(), type.effectiveRevision(), type.draftRevision());
    }

    record Effective(String code, DictionarySnapshot snapshot, long publishedVersion,
                     Set<String> visibleValues, String scopeFingerprint, long effectiveRevision, long draftRevision) {
        Set<String> selectableValues() {
            return snapshot == null ? Set.of() : snapshot.items().stream().filter(DictionaryItemView::enabled)
                    .map(DictionaryItemView::value).filter(visibleValues::contains).collect(Collectors.toSet());
        }
    }

    private static SummerException missing() { return new SummerException(CommonReturnCode.NOT_FOUND); }
}
