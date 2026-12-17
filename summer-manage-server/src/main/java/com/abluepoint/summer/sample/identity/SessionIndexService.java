package com.abluepoint.summer.sample.identity;

import org.apache.commons.codec.digest.DigestUtils;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.authorization.DesktopOAuth;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import com.abluepoint.summer.sample.authorization.application.permission.ManagedPermissionAccess;
import com.abluepoint.summer.sample.error.SampleTransportReturnCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** Redis-backed session index with bounded retry and a small circuit breaker. */
@Service
@ConditionalOnProperty(prefix = "summer.sample.session-index", name = "enabled", havingValue = "true")
final class SessionIndexService {
    private static final String AVAILABLE = "AVAILABLE";
    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;
    private final SessionIndexProperties properties;
    private final ManagedPermissionAccess permissions;
    private final ExecutorService executor = Executors.newFixedThreadPool(4, runnable -> {
        Thread thread = new Thread(runnable, "summer-session-index");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicInteger consecutiveFailures = new AtomicInteger();
    private final AtomicLong openedAt = new AtomicLong();

    SessionIndexService(StringRedisTemplate redis, ObjectMapper mapper, SessionIndexProperties properties,
                        ManagedPermissionAccess permissions) {
        this.redis = redis;
        this.mapper = mapper;
        this.properties = properties;
        this.permissions = permissions;
    }

    SessionIndexView ensureCurrent(HttpServletRequest request, Authentication authentication) {
        HttpSession session = request.getSession(false);
        if (session == null || authentication == null || !authentication.isAuthenticated()) return null;
        String reference = reference(session.getId());
        Instant now = Instant.now();
        int interval = session.getMaxInactiveInterval();
        Instant rememberUntil = RememberedLogin.deadline(request);
        Instant expiresAt = rememberUntil != null ? rememberUntil : now.plusSeconds(interval > 0 ? interval : 1_800);
        SessionAuthenticationSnapshot auth = authenticationSnapshot(authentication);
        String userAgent = request.getHeader("User-Agent");
        return execute(() -> {
            SessionRecord old = read(reference);
            if (old != null && expired(old))
                throw SummerException.withMessage(IdentityReturnCode.SESSION_REVOKED, "The server session has expired");
            SessionDevice device = old != null && old.device() != null ? old.device()
                    : SessionDevice.describe(userAgent);
            // Spring saves the password authentication before the success handler
            // replaces it with the console JWT. Both writes must use the same policy.
            Map<String, Object> claims = auth.claims();
            if (rememberUntil != null && !claims.containsKey(RememberedLogin.UNTIL)) {
                claims = new java.util.HashMap<>(claims);
                claims.put(RememberedLogin.UNTIL, rememberUntil.toString());
            }
            SessionRecord record = new SessionRecord(reference, authentication.getName(), clientId(authentication),
                    old != null && "REVOKED".equals(old.status()) ? "REVOKED" : "ACTIVE",
                    old == null ? now : old.createdAt(), old == null ? now : old.lastSeenAt(),
                    old == null ? expiresAt : old.expiresAt(), claims, auth.authorities(), device);
            if ("REVOKED".equals(record.status())) throw SummerException.withMessage(IdentityReturnCode.SESSION_REVOKED, "The server session has been revoked");
            if (!writeActive(record, ttl(record.expiresAt(), now), old))
                throw SummerException.withMessage(IdentityReturnCode.SESSION_REVOKED, "The server session has been revoked");
            return view(record, true);
        });
    }

    SessionIndexPage list(String principal, Authentication authentication, HttpServletRequest request) {
        requireRead(authentication);
        String requested = principal == null || principal.isBlank() ? authentication.getName() : principal.trim();
        if (!requested.equals(authentication.getName()) && !permissions.routeGrant(authentication, "GET", "/api/users")) {
            throw new AccessDeniedException("Permission to view other accounts required");
        }
        return listIndexed(requested, request, record -> true);
    }

    SessionIndexPage personalSessions(String username, Authentication actor, HttpServletRequest request) {
        var revision = ((JwtAuthenticationToken) actor).getToken().getClaimAsString(LocalConsoleIdentityClaims.CREDENTIAL_REVISION);
        return managedSessions(username, revision, request);
    }

    SessionIndexPage managedSessions(String username, String revision, HttpServletRequest request) {
        return listIndexed(username, request, record -> "ACTIVE".equals(record.status())
                && Objects.equals(revision, record.claims().get(LocalConsoleIdentityClaims.CREDENTIAL_REVISION)));
    }

    private SessionIndexPage listIndexed(String principal, HttpServletRequest request,
                                         java.util.function.Predicate<SessionRecord> included) {
        String current = currentReference(request);
        return execute(() -> {
            Set<String> references = redis.opsForSet().members(principalKey(principal));
            if (references == null || references.isEmpty()) return new SessionIndexPage(AVAILABLE, List.of());
            List<SessionIndexView> values = new ArrayList<>();
            for (String reference : references) {
                SessionRecord record = read(reference);
                if (record == null || expired(record)) {
                    redis.opsForSet().remove(principalKey(principal), reference);
                    continue;
                }
                if (record.principal().equals(principal) && included.test(record))
                    values.add(view(record, Objects.equals(current, reference)));
            }
            values.sort(Comparator.comparing(SessionIndexView::lastSeenAt).reversed());
            return new SessionIndexPage(AVAILABLE, values);
        });
    }

    SessionIndexOperation revoke(String reference, Authentication authentication, HttpServletRequest request) {
        validateReference(reference);
        requireWrite(authentication);
        return revokeIndexed(reference, prior -> prior.principal().equals(authentication.getName())
                || permissions.routeGrant(authentication, "PATCH", "/api/users/{username}"));
    }

    SessionIndexOperation revokePersonal(String reference, String username) {
        validateReference(reference);
        return revokeIndexed(reference, prior -> prior.principal().equals(username));
    }

    private SessionIndexOperation revokeIndexed(String reference, java.util.function.Predicate<SessionRecord> allowed) {
        return execute(() -> {
            SessionRecord prior = read(reference);
            if (prior == null || expired(prior)) throw SummerException.withMessage(IdentityReturnCode.SESSION_NOT_FOUND, "The session was not found");
            if (!allowed.test(prior)) {
                throw new AccessDeniedException("Session belongs to another principal");
            }
            SessionRecord revoked = new SessionRecord(prior.sessionRef(), prior.principal(), prior.clientId(), "REVOKED",
                    prior.createdAt(), Instant.now(), prior.expiresAt(), prior.claims(), prior.authorities(), prior.device());
            writeRevoked(revoked);
            return new SessionIndexOperation(reference, "REVOKED", "BOUND_TOKENS_REVOKED");
        });
    }

    void revokeCurrent(HttpServletRequest request, Authentication authentication) {
        HttpSession session = request.getSession(false);
        if (session == null) {
            // BearerSessionIsolationFilter hides cookies. Revoke only the grant's
            // own login, even if the caller also supplied another user's cookie.
            if (authentication instanceof JwtAuthenticationToken bearer && bearer.isAuthenticated()) {
                String bound = bearer.getToken().getClaimAsString(LocalConsoleTokenConfiguration.SESSION_REF);
                if (bound != null) revokePersonal(bound, bearer.getName());
            }
            return;
        }
        String ref = reference(session.getId());
        execute(() -> {
            SessionRecord prior = read(ref);
            if (prior != null) {
                writeRevoked(new SessionRecord(prior.sessionRef(), prior.principal(), prior.clientId(), "REVOKED",
                        prior.createdAt(), Instant.now(), prior.expiresAt(), prior.claims(), prior.authorities(), prior.device()));
            }
            return null;
        });
    }

    static String desktopReference(String grantId) {
        return digest(DesktopOAuth.CLIENT_ID + ":" + grantId);
    }

    // The child is a revocable index entry, never a servlet login. Register
    // it atomically with the parent status check, without touching the cookie
    // or idle timeout. Expiry of the parent does not remove the child.
    private static final DefaultRedisScript<Long> REMEMBER_DESKTOP = new DefaultRedisScript<>("""
            local source = redis.call('GET', KEYS[1])
            if not source then return 0 end
            local parent = cjson.decode(source)
            if parent.status ~= 'ACTIVE' or parent.principal ~= ARGV[1] then return 0 end
            local old = redis.call('GET', KEYS[2])
            if old then
              if old == ARGV[2] then return 1 end
              return 0
            end
            redis.call('SET', KEYS[2], ARGV[2], 'PX', ARGV[3])
            for i = 3, 4 do
              redis.call('SADD', KEYS[i], ARGV[4])
              if redis.call('PTTL', KEYS[i]) < tonumber(ARGV[3]) then redis.call('PEXPIRE', KEYS[i], ARGV[3]) end
            end
            return 1
            """, Long.class);

    String rememberDesktop(String grantId, String browser, String principal, Duration lifetime) {
        String ref = desktopReference(grantId);
        Instant now = Instant.now();
        Instant until = now.plus(lifetime);
        String prefix = properties.getNamespace() + ":session:";
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCompletion(int status) {
                    if (status == STATUS_ROLLED_BACK) forgetDesktop(new DesktopOAuth.GrantRemoved(grantId, principal));
                }
            });
        }
        return execute(() -> {
            var source = read(browser);
            if (source == null || expired(source) || !"ACTIVE".equals(source.status())
                    || !principal.equals(source.principal()) || DesktopOAuth.CLIENT_ID.equals(source.clientId())) return null;
            Map<String, Object> claims = new java.util.HashMap<>();
            claims.put(RememberedLogin.UNTIL, until.toString());
            claims.put("browser", browser);
            String revision = LocalConsoleIdentityClaims.CREDENTIAL_REVISION;
            if (source.claims().containsKey(revision)) claims.put(revision, source.claims().get(revision));
            var desktop = new SessionRecord(ref, principal, DesktopOAuth.CLIENT_ID, "ACTIVE", now, now, until,
                    claims, List.of(), new SessionDevice("Summer Client", null));
            Long created = redis.execute(REMEMBER_DESKTOP, List.of(prefix + browser, prefix + ref,
                    principalKey(principal), prefix + browser + ":desktops"), principal,
                    mapper.writeValueAsString(desktop), Long.toString(ttl(until, Instant.now()).toMillis()), ref);
            return Long.valueOf(1).equals(created) ? ref : null;
        });
    }

    @EventListener
    void forgetDesktop(DesktopOAuth.GrantRemoved event) {
        String ref = desktopReference(event.id());
        execute(() -> {
            SessionRecord record = read(ref);
            if (record != null && DesktopOAuth.CLIENT_ID.equals(record.clientId())
                    && event.username().equals(record.principal())) {
                String prefix = properties.getNamespace() + ":session:";
                redis.opsForSet().remove(prefix + record.claims().get("browser") + ":desktops", ref);
                redis.opsForSet().remove(principalKey(event.username()), ref);
                redis.delete(prefix + ref);
            }
            return null;
        });
    }

    boolean activeFor(String reference, String principal) {
        if (reference == null || !reference.matches("[a-f0-9]{64}") || principal == null) return false;
        SessionRecord record = execute(() -> read(reference));
        return record != null && reference.equals(record.sessionRef()) && principal.equals(record.principal())
                && "ACTIVE".equals(record.status()) && record.expiresAt() != null && !expired(record);
    }

    SessionRecord load(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) return null;
        return execute(() -> read(reference(sessionId)));
    }

    void assertActive(HttpServletRequest request, Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()) return;
        HttpSession session = request.getSession(false);
        if (session == null) return;
        SessionRecord record = load(session.getId());
        if (record != null && "REVOKED".equals(record.status())) throw SummerException.withMessage(IdentityReturnCode.SESSION_REVOKED, "The server session has been revoked");
        if (record != null && expired(record)) throw SummerException.withMessage(IdentityReturnCode.SESSION_REVOKED, "The server session has been revoked");
    }

    SessionAuthenticationSnapshot authenticationSnapshot(Authentication authentication) {
        if (authentication instanceof JwtAuthenticationToken jwt) {
            return new SessionAuthenticationSnapshot(authentication.getName(), jwt.getToken().getClaims(),
                    authorities(authentication), jwt.getToken().getIssuedAt(), jwt.getToken().getExpiresAt());
        }
        return new SessionAuthenticationSnapshot(authentication.getName(), Map.of(), authorities(authentication), null, null);
    }

    @jakarta.annotation.PreDestroy
    void close() { executor.shutdownNow(); }

    private <T> T execute(Callable<T> callback) {
        long now = System.currentTimeMillis();
        long opened = openedAt.get();
        if (opened > 0 && now - opened < properties.getOpenDurationMs()) throw SummerException.withMessage(SampleTransportReturnCode.SESSION_STORE_UNAVAILABLE, "Shared session storage is unavailable");
        if (opened > 0) openedAt.compareAndSet(opened, 0);
        Throwable lastFailure = null;
        for (int attempt = 0; attempt <= properties.getRetries(); attempt++) {
            Future<T> future = executor.submit(callback);
            try {
                T value = future.get(properties.getTimeoutMs(), TimeUnit.MILLISECONDS);
                consecutiveFailures.set(0);
                return value;
            } catch (TimeoutException exception) {
                lastFailure = exception;
                future.cancel(true);
            } catch (InterruptedException exception) {
                lastFailure = exception;
                Thread.currentThread().interrupt();
                break;
            } catch (ExecutionException exception) {
                Throwable cause = exception.getCause() == null ? exception : exception.getCause();
                if (cause instanceof SummerException failure
                        && (failure.returnCode() == IdentityReturnCode.SESSION_REVOKED
                        || failure.returnCode() == IdentityReturnCode.SESSION_NOT_FOUND)) throw failure;
                if (cause instanceof AccessDeniedException denied) throw denied;
                lastFailure = cause;
            }
        }
        int failures = consecutiveFailures.incrementAndGet();
        if (failures >= properties.getFailureThreshold()) openedAt.set(System.currentTimeMillis());
        throw SummerException.withMessage(SampleTransportReturnCode.SESSION_STORE_UNAVAILABLE, "Shared session storage is unavailable", lastFailure);
    }

    private SessionRecord read(String reference) {
        String json = redis.opsForValue().get(properties.getNamespace() + ":session:" + reference);
        if (json == null) return null;
        try { return mapper.readValue(json, SessionRecord.class); }
        catch (JacksonException exception) { throw new IllegalStateException("Invalid shared session record", exception); }
    }

    // Each mutation is atomic with respect to revocation. No stale ACTIVE write can
    // overwrite the tombstone, and reads cannot recreate a missing login record.
    private static final org.springframework.data.redis.core.script.DefaultRedisScript<Long> ACTIVE =
            new org.springframework.data.redis.core.script.DefaultRedisScript<>("""
                local old = redis.call('GET', KEYS[1])
                if not old and ARGV[3] ~= 'create' then return 0 end
                if old then
                  local prior = cjson.decode(old)
                  local next = cjson.decode(ARGV[1])
                  if prior.status ~= 'ACTIVE' or prior.principal ~= next.principal then return 0 end
                  -- For a fixed deadline the remaining TTL cannot order updates.
                  -- Compare the observation we read and keep the original Redis expiry.
                  if prior.expiresAt == next.expiresAt then
                    if prior.lastSeenAt == cjson.decode(ARGV[5]) then
                      redis.call('SET', KEYS[1], ARGV[1], 'KEEPTTL')
                    end
                    return 1
                  end
                  if redis.call('PTTL', KEYS[1]) > tonumber(ARGV[2]) then return 1 end
                end
                redis.call('SET', KEYS[1], ARGV[1], 'PX', ARGV[2])
                redis.call('SADD', KEYS[2], ARGV[4])
                local priorTtl = redis.call('PTTL', KEYS[2])
                if priorTtl < tonumber(ARGV[2]) then redis.call('PEXPIRE', KEYS[2], ARGV[2]) end
                return 1
                """, Long.class);
    private static final org.springframework.data.redis.core.script.DefaultRedisScript<Long> REVOKE =
            new org.springframework.data.redis.core.script.DefaultRedisScript<>("""
                local old = redis.call('GET', KEYS[1])
                if not old then return 0 end
                local record = cjson.decode(old)
                record.status = 'REVOKED'
                record.lastSeenAt = ARGV[1]
                -- Lua cjson turns an empty array into {}. The revoked record
                -- needs no authorities; SessionRecord defaults an absent list to [].
                record.authorities = nil
                redis.call('SET', KEYS[1], cjson.encode(record), 'KEEPTTL')
                -- Explicit sign-out/revocation also ends this browser's desktop grants.
                for _, ref in ipairs(redis.call('SMEMBERS', KEYS[2])) do
                  redis.call('DEL', ARGV[2] .. ref)
                  redis.call('SREM', KEYS[3], ref)
                end
                redis.call('DEL', KEYS[2])
                return 1
                """, Long.class);

    SessionRecord touch(String sessionId, int interval, long ageMillis) {
        return execute(() -> {
            SessionRecord prior = read(reference(sessionId));
            if (prior == null || expired(prior) || !"ACTIVE".equals(prior.status())) return null;
            Instant now = Instant.now();
            if (ageMillis < 0 || ageMillis >= 1_800_000) return null;
            Instant activity = now.minusMillis(ageMillis);
            if (!activity.isAfter(prior.lastSeenAt())) return prior;
            // Input updates lastSeenAt for both policies. Only a normal login slides.
            Instant expiry = prior.claims().containsKey(RememberedLogin.UNTIL)
                    ? prior.expiresAt() : activity.plusSeconds(interval > 0 ? interval : 1_800);
            SessionRecord next = new SessionRecord(prior.sessionRef(), prior.principal(), prior.clientId(), prior.status(),
                    prior.createdAt(), activity, expiry, prior.claims(), prior.authorities(), prior.device());
            return writeActive(next, ttl(expiry, now), prior) ? next : null;
        });
    }

    private boolean writeActive(SessionRecord record, Duration ttl, SessionRecord previous) {
        try {
            boolean create = previous == null && !record.claims().containsKey(LocalConsoleTokenConfiguration.SESSION_REF);
            Long result = redis.execute(ACTIVE, List.of(properties.getNamespace() + ":session:" + record.sessionRef(),
                    principalKey(record.principal())), mapper.writeValueAsString(record), Long.toString(ttl.toMillis()),
                    create ? "create" : "touch", record.sessionRef(),
                    previous == null ? "null" : mapper.writeValueAsString(previous.lastSeenAt()));
            return Long.valueOf(1).equals(result);
        } catch (JacksonException exception) {
            throw new IllegalStateException("Unable to encode shared session record", exception);
        }
    }

    private void writeRevoked(SessionRecord record) {
        String prefix = properties.getNamespace() + ":session:";
        redis.execute(REVOKE, List.of(prefix + record.sessionRef(), prefix + record.sessionRef() + ":desktops",
                principalKey(record.principal())), record.lastSeenAt().toString(), prefix);
    }

    private SessionIndexView view(SessionRecord record, boolean current) {
        return new SessionIndexView(record.sessionRef(), record.principal(), record.clientId(), record.status(),
                record.createdAt(), record.lastSeenAt(), record.expiresAt(), current, record.device());
    }

    private static Duration ttl(Instant expiresAt, Instant now) { return Duration.ofMillis(Math.max(1_000, expiresAt.toEpochMilli() - now.toEpochMilli())); }
    private static boolean expired(SessionRecord record) { return record.expiresAt() != null && !record.expiresAt().isAfter(Instant.now()); }
    private static List<String> authorities(Authentication authentication) { return authentication.getAuthorities().stream().map(GrantedAuthority::getAuthority).sorted().toList(); }
    private static String clientId(Authentication authentication) { return authentication instanceof JwtAuthenticationToken jwt && jwt.getToken().getClaimAsString("client_id") != null ? jwt.getToken().getClaimAsString("client_id") : "summer-ui"; }
    private String principalKey(String principal) { return properties.getNamespace() + ":principal-sessions:" + digest(principal); }
    static String reference(String sessionId) { return digest(sessionId); }
    private static String digest(String value) {
        return DigestUtils.sha256Hex(value);
    }
    private static void validateReference(String reference) { if (reference == null || !reference.matches("[a-f0-9]{64}")) throw SummerException.withMessage(IdentityReturnCode.SESSION_REFERENCE_INVALID, "The session reference must be a 64-character hexadecimal value"); }
    private static String currentReference(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session != null) return reference(session.getId());
        return request.getUserPrincipal() instanceof JwtAuthenticationToken bearer
                ? bearer.getToken().getClaimAsString(LocalConsoleTokenConfiguration.SESSION_REF) : null;
    }
    private static void requireRead(Authentication authentication) { if (!has(authentication, "SCOPE_platform.capabilities.read")) throw new AccessDeniedException("Session read capability denied"); }
    private static void requireWrite(Authentication authentication) { if (!has(authentication, "SCOPE_platform.capabilities.write")) throw new AccessDeniedException("Session write capability denied"); }
    private static boolean has(Authentication authentication, String authority) { return authentication != null && authentication.getAuthorities().stream().anyMatch(value -> authority.equals(value.getAuthority())); }
}
