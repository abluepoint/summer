package com.abluepoint.summer.sample.authorization.application.data;

import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.authorization.application.permission.ManagedPermissionAccess;
import com.abluepoint.summer.sample.authorization.domain.permission.PermissionReturnCode;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.abluepoint.summer.sample.persistence.JpaQueries;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.stereotype.Service;

/** A preview resolves a persisted subject and a real row through its registered adapter. */
@Service
public class DataResourcePreviewService {
  private final ApplicationQueryService applications;
  private final DataReadService reads;
  private final DataResourceRegistry registry;
  private final ManagedPermissionAccess access;
  private final JpaQueries db;

  public DataResourcePreviewService(ApplicationQueryService applications, DataReadService reads,
      DataResourceRegistry registry, ManagedPermissionAccess access, JpaQueries db) {
    this.applications = applications; this.reads = reads; this.registry = registry;
    this.access = access; this.db = db;
  }

  public Object preview(Domain domain, String resource, Map<String, Object> body) {
    if ("applications".equals(resource)) return applications.preview(domain, resource, body);
    if (!Set.of("dictionaries", "system-parameters").contains(resource)
        || !body.keySet().equals(Set.of("subject", "recordId", "action"))
        || !(body.get("subject") instanceof String subject) || subject.isBlank()
        || !(body.get("recordId") instanceof String recordId)
        || !(body.get("action") instanceof String action))
      throw SummerException.withMessage(PermissionReturnCode.INVALID,
          "Registered resource, domain and persisted subject/record/action required");
    registry.require(domain, resource, action);
    var target = UsernamePasswordAuthenticationToken.authenticated(subject, "", List.of());
    // Table and primary key are trusted application registration, never request-provided SQL.
    String table = "dictionaries".equals(resource) ? "summer_dictionary_type" : "summer_system_parameter";
    java.util.function.Function<DataReadService.Scope, Object> query = scope -> {
      if (!access.active(domain, target))
        throw SummerException.withMessage(PermissionReturnCode.INVALID, "Unknown active subject");
      var range = registry.configurationProjection(scope);
      var bindings = new HashMap<String, Object>(range.bindings());
      bindings.put("recordId", recordId);
      return Map.of("allowed", db.queryForObject("select count(*) from " + table
          + " where id=:recordId and (" + range.predicate() + ")", bindings, Long.class) > 0,
          "revision", scope.revision());
    };
    return reads.read(domain, resource, action, target, query);
  }
}
