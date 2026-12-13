package com.abluepoint.summer.sample.authorization.application.permission;

import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.authorization.domain.permission.PermissionReturnCode;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import java.util.*;
import com.abluepoint.summer.sample.persistence.JpaQueries;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * One collection version for each permission/type, independent of discovery and definition
 * versions.
 */
@Service
public class PermissionResourceBindingService {
  private final JpaQueries db;
  private final tools.jackson.databind.ObjectMapper json;
  private final com.abluepoint.summer.sample.authorization.AuthorizationAuditStore audit;
  private final com.abluepoint.summer.sample.authorization.AuthorizationChangeEventService events;
  private final PermissionResourceAssociations associations;
  private final Map<String, TrustedPermissionResourceResolver> resolvers;

  public PermissionResourceBindingService(
      JpaQueries db,
      tools.jackson.databind.ObjectMapper json,
      com.abluepoint.summer.sample.authorization.AuthorizationAuditStore audit,
      com.abluepoint.summer.sample.authorization.AuthorizationChangeEventService events,
      PermissionResourceAssociations associations,
      List<TrustedPermissionResourceResolver> resolvers) {
    this.db = db;
    this.json = json;
    this.audit = audit;
    this.events = events;
    this.associations = associations;
    this.resolvers =
        resolvers.stream()
            .collect(
                java.util.stream.Collectors.toUnmodifiableMap(
                    TrustedPermissionResourceResolver::type,
                    java.util.function.Function.identity()));
  }

  private void permission(Domain d, String id, String type) {
    if (!Set.of("INTERFACE", "MENU").contains(type))
      throw SummerException.withMessage(PermissionReturnCode.INVALID, "Unsupported resource type");
    var rows =
        db.queryForList(
            "select type from summer_permission where domain_key=? and permission_id=?",
            d.key(),
            id);
    if (rows.isEmpty())
      throw SummerException.withMessage(PermissionReturnCode.NOT_FOUND, "Permission not found");
    if ("DATA".equals(rows.getFirst().get("type")))
      throw SummerException.withMessage(
          PermissionReturnCode.INVALID, "Only business permissions can bind interface and menu resources");
  }

  @Transactional(readOnly = true)
  public PermissionService.Result readCatalog(Domain requester, String id, String type) {
    Domain owner = db.queryForObject("select count(*) from summer_permission where domain_key='PLATFORM:platform' and permission_id=?", Integer.class, id) == 1
        ? Domain.platform() : requester;
    return read(owner, id, type);
  }

  @Transactional(readOnly = true)
  public PermissionService.Result read(Domain d, String id, String type) {
    permission(d, id, type);
    var versions =
        db.queryForList(
            "select version from summer_permission_resource_control where domain_key=? and"
                + " resource_type=? and control_kind='COLLECTION' and target_id=?",
            Long.class,
            d.key(),
            type,
            id);
    long version = versions.isEmpty() ? 0 : versions.getFirst();
    var ids =
        db.queryForList(
            "select resource_id from summer_permission_resource where domain_key=? and"
                + " permission_id=? and resource_type=? order by resource_id",
            String.class,
            d.key(),
            id,
            type);
    return new PermissionService.Result(
        Map.of("permissionId", id, "resourceType", type, "resourceIds", ids, "version", version),
        200,
        version);
  }

  private static SummerException fail(PermissionReturnCode code, String message) {
    return SummerException.withMessage(code, message);
  }

  private void control(Domain d, String type, String kind, String id) {
    db.update(
        "insert into summer_permission_resource_control values (?,?,?,?,0) on duplicate key update"
            + " target_id=target_id",
        d.key(),
        type,
        kind,
        id);
    db.queryForList(
        "select version from summer_permission_resource_control where domain_key=? and"
            + " resource_type=? and control_kind=? and target_id=? for update",
        d.key(),
        type,
        kind,
        id);
  }

  private void advance(Domain d, String type, String kind, String id) {
    db.update(
        "update summer_permission_resource_control set version=version+1 where domain_key=? and"
            + " resource_type=? and control_kind=? and target_id=?",
        d.key(),
        type,
        kind,
        id);
  }

  @Transactional
  public PermissionService.Result replace(
      Domain d,
      String actor,
      String id,
      String type,
      List<String> resourceIds,
      String ifMatch,
      String key,
      String requestId) {
    if (!Set.of("INTERFACE", "MENU").contains(type)
        || resourceIds == null
        || resourceIds.size() > 10000
        || resourceIds.stream()
            .anyMatch(
                x -> x == null || x.isBlank() || x.length() > ("MENU".equals(type) ? 160 : 96)))
      throw fail(PermissionReturnCode.INVALID, "An explicit resource ID list is required");
    if (!PermissionMutation.validKey(key))
      throw fail(PermissionReturnCode.INVALID, "Idempotency-Key required");
    var ids = resourceIds.stream().distinct().sorted().toList();
    var locked =
        db.queryForList(
            "select engine_mode from summer_authorization_domain where domain_key=? for update",
            d.key());
    if (locked.isEmpty() || !"MANAGED".equals(locked.getFirst().get("engine_mode")))
      throw fail(PermissionReturnCode.CONFLICT, "Managed domain required");
    String operation = "resource-bindings:" + type + ":" + id;
    var mutation = PermissionMutation.request(db, json, d.key(), actor, operation, key,
        Arrays.asList(type, id, ids, ifMatch));
    var replay = mutation.replay("Idempotency key reused");
    if (replay != null) return replay;
    permission(d, id, type);
    control(d, type, "COLLECTION", id);
    var resolver = resolvers.get(type);
    if (resolver == null && !ids.isEmpty())
      throw fail(PermissionReturnCode.INVALID, "Trusted resource adapter required");
    if (resolver != null) resolver.prepare(d);
    var current = read(d, id, type);
    if (ifMatch == null || ifMatch.isBlank())
      throw SummerException.withMessage(
          com.abluepoint.summer.sample.error.SampleTransportReturnCode.PERMISSION_CONDITION_REQUIRED,
          "If-Match is required");
    if (!ifMatch.matches("\"[0-9]+\"")) throw fail(PermissionReturnCode.INVALID, "Invalid If-Match");
    if (!ifMatch.equals("\"" + current.version() + "\""))
      throw SummerException.withMessage(
          com.abluepoint.summer.sample.error.SampleTransportReturnCode.PERMISSION_STALE,
          "The association collection has changed");
    var old =
        db.queryForList(
            "select resource_id from summer_permission_resource where domain_key=? and"
                + " permission_id=? and resource_type=? order by resource_id",
            String.class,
            d.key(),
            id,
            type);
    var affected = new TreeSet<>(old);
    affected.addAll(ids);
    for (String resource : affected) control(d, type, "RESOURCE", resource);
    db.queryForList(
        "select permission_id from summer_permission where domain_key=? and permission_id=? for"
            + " update",
        d.key(),
        id);
    var resolved = ids.stream().map(value -> resolver.resolve(d, value)).toList();
    for (int i = 0; i < resolved.size(); i++)
      if (!ids.get(i).equals(resolved.get(i).id()) || !type.equals(resolved.get(i).type()))
        throw fail(PermissionReturnCode.INVALID, "Invalid trusted resource identity");
    db.update(
        "delete from summer_permission_resource where domain_key=? and permission_id=? and"
            + " resource_type=?",
        d.key(),
        id,
        type);
    for (var resource : resolved) associations.bind(d, id, resource);
    advance(d, type, "COLLECTION", id);
    for (String resource : affected) advance(d, type, "RESOURCE", resource);
    var result = read(d, id, type);
    audit.mutation(d.key(), id, "PERMISSION_" + type + "_BINDINGS", requestId, actor);
    events.enqueue(
        d, "PERMISSION", id, "PERMISSION_RESOURCE_BINDINGS_CHANGED", result.version(), requestId);
    return mutation.save(result);
  }
}
