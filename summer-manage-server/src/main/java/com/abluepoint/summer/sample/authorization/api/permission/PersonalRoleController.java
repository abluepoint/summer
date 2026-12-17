package com.abluepoint.summer.sample.authorization.api.permission;

import com.abluepoint.summer.mvc.annotation.*;
import com.abluepoint.summer.mvc.request.RequestIdAccessor;
import com.abluepoint.summer.sample.authorization.application.permission.*;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import java.util.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/platform/personal/roles")
public class PersonalRoleController {
  private static final Domain PLATFORM = Domain.platform();
  private final ManagedRoleService roles;
  private final PermissionManagementGuard guard;
  private final RequestIdAccessor requests;

  private final PlatformUserGroups.Kind kind;

  @org.springframework.beans.factory.annotation.Autowired
  public PersonalRoleController(ManagedRoleService roles, PermissionManagementGuard guard, RequestIdAccessor requests) {
    this(roles, guard, requests, PlatformUserGroups.Kind.PERSONAL);
  }

  protected PersonalRoleController(ManagedRoleService roles, PermissionManagementGuard guard,
      RequestIdAccessor requests, PlatformUserGroups.Kind kind) {
    this.kind = kind;
    this.roles = roles;
    this.guard = guard;
    this.requests = requests;
  }

  @GetMapping
  @Field(param="page", style="requestIntegerParameterStyle", required=false)
  @Field(param="size", style="requestIntegerParameterStyle", required=false)
  public Object list(Authentication actor, @RequestParam Map<String,String> query) {
    guard.require(PLATFORM, actor, false);
    return roles.list(PLATFORM, query, kind);
  }

  @GetMapping("/{id}")
  @Field(param="id", style="platformDepartmentIdStyle")
  public Object read(Authentication actor, @PathVariable String id) {
    guard.require(PLATFORM, actor, false);
    return roles.role(PLATFORM, id, kind);
  }

  @PostMapping
  @Field(param="name", style="platformDirectoryTextStyle")
  @Field(param="code", style="platformAccountNameStyle")
  public Object create(Authentication actor, @RequestBody Map<String,Object> body,
      @RequestHeader(value="Idempotency-Key", required=false) String key) {
    return write(actor, null, "role", "POST", body, null, key);
  }

  @PatchMapping("/{id}")
  @Field(param="id", style="platformDepartmentIdStyle")
  @Field(param="name", style="platformDirectoryTextStyle", required=false)
  @Field(param="status", style="requestTextStyle", required=false)
  public Object edit(Authentication actor, @PathVariable String id, @RequestBody Map<String,Object> body,
      @RequestHeader(value="If-Match", required=false) String version,
      @RequestHeader(value="Idempotency-Key", required=false) String key) {
    return write(actor, id, "role", "PATCH", body, version, key);
  }

  public record Permission(String permissionId) {}
  public record Selection(List<Permission> permissions) {}

  @PutMapping("/{id}/permissions")
  @Field(param="id", style="platformDepartmentIdStyle")
  @FieldList(param="permissions", minSize = 0, required=false, maxSize=10000, items=@Field(param="permissionId", style="platformAccountNameStyle"))
  public Object permissions(Authentication actor, @PathVariable String id, @RequestBody Selection body,
      @RequestHeader(value="If-Match", required=false) String version,
      @RequestHeader(value="Idempotency-Key", required=false) String key) {
    return write(actor, id, "permissions", "PUT",
        Map.of("permissionIds", body.permissions() == null ? List.of() : body.permissions().stream().map(Permission::permissionId).toList()), version, key);
  }

  @DeleteMapping("/{id}")
  @Field(param="id", style="platformDepartmentIdStyle")
  public Object delete(Authentication actor, @PathVariable String id,
      @RequestHeader(value="If-Match", required=false) String version,
      @RequestHeader(value="Idempotency-Key", required=false) String key) {
    return write(actor, id, "role", "DELETE", Map.of(), version, key);
  }

  private Object write(Authentication actor, String id, String target, String method, Map<String,Object> body,
      String version, String key) {
    guard.require(PLATFORM, actor, true);
    return roles.mutate(PLATFORM, actor.getName(), target, id, method, body, version, key,
        requests.currentRequestId(), kind).body();
  }
}
