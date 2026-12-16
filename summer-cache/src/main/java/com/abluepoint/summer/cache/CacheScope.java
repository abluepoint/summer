package com.abluepoint.summer.cache;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

/**
 * Construct only from server-verified context. Proof identifies the current authoritative
 * revision(s), visibility and delegation, never a bearer credential or a cached ALLOW.
 */
public record CacheScope(CachePolicy.Scope kind, String domain, String organization, String subject,
                         String proof) {
    public CacheScope {
        Objects.requireNonNull(kind);
        required(domain);
        switch (kind) {
            case GLOBAL -> { if (!"global".equals(domain)) throw new IllegalArgumentException("Global scope required"); }
            case PLATFORM -> { if (!"PLATFORM:platform".equals(domain)) throw new IllegalArgumentException("Platform required"); }
            case TENANT, ORGANIZATION -> {
                if (!domain.startsWith("TENANT:") || domain.substring("TENANT:".length()).isBlank())
                    throw new IllegalArgumentException("Tenant required");
                if (kind == CachePolicy.Scope.ORGANIZATION) required(organization);
            }
            case USER, AUTHORIZATION -> {
                if (!domain.equals("PLATFORM:platform")
                        && (!domain.startsWith("TENANT:") || domain.substring("TENANT:".length()).isBlank()))
                    throw new IllegalArgumentException("Platform or tenant required");
                required(subject);
                if (kind == CachePolicy.Scope.AUTHORIZATION) required(proof);
            }
        }
    }

    public static CacheScope global() { return new CacheScope(CachePolicy.Scope.GLOBAL, "global", null, null, null); }
    public static CacheScope tenant(String id) {
        required(id);
        return new CacheScope(CachePolicy.Scope.TENANT, "TENANT:" + id, null, null, null);
    }

    void check(CachePolicy policy) {
        if (policy.scope() != kind) throw new IllegalArgumentException("Incorrect cache isolation scope");
        if (policy.consistency() == CachePolicy.Consistency.STRICT) required(proof);
    }

    static void required(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Missing cache identity");
    }

    /** Length framing distinguishes null, empty strings, embedded separators and reordered components. */
    public static String digest(String... parts) {
        try {
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            for (String part : parts) {
                byte[] bytes = part == null ? null : part.getBytes(StandardCharsets.UTF_8);
                hash.update(ByteBuffer.allocate(4).putInt(bytes == null ? -1 : bytes.length).array());
                if (bytes != null) hash.update(bytes);
            }
            return HexFormat.of().formatHex(hash.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
