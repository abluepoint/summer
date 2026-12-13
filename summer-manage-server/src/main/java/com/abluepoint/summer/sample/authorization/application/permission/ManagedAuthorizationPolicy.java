package com.abluepoint.summer.sample.authorization.application.permission;

import com.abluepoint.summer.sample.authorization.*;
import com.abluepoint.summer.security.authorization.ResourceAuthorization;
import org.springframework.stereotype.Service;

@Service
final class ManagedAuthorizationPolicy implements AuthorizationPolicy {
  private final ManagedPermissionAccess access;
  private final com.abluepoint.summer.cache.SummerCache cache;

  ManagedAuthorizationPolicy(ManagedPermissionAccess access, com.abluepoint.summer.cache.SummerCache cache) {
    this.cache = cache;
    this.access = access;
  }

  @Override
  public ResourceAuthorization.Decision decide(ResourceAuthorization.Request r, long revision, Long catalogRevision) {
    var principal = r.principal();
    if (!access.authenticated(principal) || (!r.domain().equals(ResourceAuthorization.Domain.platform())
            && catalogRevision == null)) return decide(r,revision);
    // Resolve lazily: PUBLIC and AUTHENTICATED resources do not need a role query.
    java.util.function.Supplier<ManagedPermissionAccess.Grants> grants = () -> {
      var scope = new com.abluepoint.summer.cache.CacheScope(
            com.abluepoint.summer.cache.CachePolicy.Scope.AUTHORIZATION, r.domain().key(), null,
            principal.getName(), revision + ":" + catalogRevision + ":" + access.roleFingerprint(r.domain(),principal));
      return cache.get(scope, "authorization", "grants", ManagedPermissionAccess.Grants.class,
              () -> access.grants(r.domain(), principal));
    };
    // Identity, membership, resource status, binding and delegation are still checked on this request.
    boolean allowed = access.allows(r.domain(), principal, r.resource().type(), r.resource().id(),
            grants);
    return new ResourceAuthorization.Decision(allowed,
        allowed ? "CURRENT_PERMISSION_ALLOW" : "NO_APPLICABLE_PERMISSION", revision, r.domain(), r.resource());
  }

  @Override
  public String mode() {
    return "MANAGED";
  }

  @Override
  public ResourceAuthorization.Decision decide(ResourceAuthorization.Request r, long revision) {
    boolean allowed =
        access.allows(r.domain(), r.principal(), r.resource().type(), r.resource().id());
    return new ResourceAuthorization.Decision(
        allowed,
        allowed ? "CURRENT_PERMISSION_ALLOW" : "NO_APPLICABLE_PERMISSION",
        revision,
        r.domain(),
        r.resource());
  }
}
