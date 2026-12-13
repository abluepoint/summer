package com.abluepoint.summer.sample.authorization.api.permission;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.annotation.FieldList;
import com.abluepoint.summer.sample.authorization.application.permission.EnterpriseUserGroups;
import com.abluepoint.summer.sample.authorization.application.permission.EnterpriseUserGroups.*;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/enterprises/{enterpriseId}")
public class EnterpriseUserGroupController {
  private final EnterpriseUserGroups groups;

  public EnterpriseUserGroupController(EnterpriseUserGroups groups) { this.groups = groups; }

  @GetMapping("/user-groups")
  @Field(param="enterpriseId", style="requestTextStyle")
  public Object catalog(@PathVariable String enterpriseId, Authentication actor) {
    return groups.catalog(Domain.enterprise(enterpriseId), actor);
  }

  @PostMapping("/user-groups")
  @Field(param="enterpriseId", style="requestTextStyle")
  @Field(param="name", style="platformDirectoryTextStyle")
  @Field(param="description", style="groupDescriptionStyle", required=false)
  public Object create(@PathVariable String enterpriseId, Authentication actor,
      @RequestHeader(value="If-Match", required=false) String version, @RequestBody Details input) {
    return groups.details(Domain.enterprise(enterpriseId), actor, version, null, input);
  }

  @PutMapping("/user-groups/{id}")
  @Field(param="enterpriseId", style="requestTextStyle")
  @Field(param="id", style="platformDepartmentIdStyle")
  @Field(param="name", style="platformDirectoryTextStyle")
  @Field(param="description", style="groupDescriptionStyle", required=false)
  public Object edit(@PathVariable String enterpriseId, Authentication actor, @PathVariable String id,
      @RequestHeader(value="If-Match", required=false) String version, @RequestBody Details input) {
    return groups.details(Domain.enterprise(enterpriseId), actor, version, id, input);
  }

  @PutMapping("/user-groups/{id}/roles")
  @Field(param="enterpriseId", style="requestTextStyle")
  @Field(param="id", style="platformDepartmentIdStyle")
  @FieldList(param="roles", minSize = 0, required=false, maxSize=10000, items=@Field(param="roleId", style="platformAccountNameStyle"))
  public Object roles(@PathVariable String enterpriseId, Authentication actor, @PathVariable String id,
      @RequestHeader(value="If-Match", required=false) String version, @RequestBody RoleSelection input) {
    return groups.roles(Domain.enterprise(enterpriseId), actor, version, id, input);
  }

  @DeleteMapping("/user-groups/{id}")
  @Field(param="enterpriseId", style="requestTextStyle")
  @Field(param="id", style="platformDepartmentIdStyle")
  public Object delete(@PathVariable String enterpriseId, Authentication actor, @PathVariable String id,
      @RequestHeader(value="If-Match", required=false) String version) {
    return groups.delete(Domain.enterprise(enterpriseId), actor, version, id);
  }

  @GetMapping("/members/{memberId}/user-groups")
  @Field(param="enterpriseId", style="requestTextStyle")
  @Field(param="memberId", style="platformDepartmentIdStyle")
  public Object member(@PathVariable String enterpriseId, Authentication actor, @PathVariable String memberId) {
    return groups.member(Domain.enterprise(enterpriseId), actor, memberId);
  }

  @PutMapping("/members/{memberId}/user-groups")
  @Field(param="enterpriseId", style="requestTextStyle")
  @Field(param="memberId", style="platformDepartmentIdStyle")
  @FieldList(param="groups", minSize = 0, required=false, maxSize=10000, items=@Field(param="groupId", style="platformDepartmentIdStyle"))
  public Object assign(@PathVariable String enterpriseId, Authentication actor, @PathVariable String memberId,
      @RequestHeader(value="If-Match", required=false) String version, @RequestBody GroupSelection input) {
    return groups.assign(Domain.enterprise(enterpriseId), actor, version, memberId, input);
  }

  @PutMapping("/user-roster/user-groups/{id}")
  @Field(param="enterpriseId",style="requestTextStyle")
  @Field(param="id",style="platformDepartmentIdStyle")
  @FieldList(param="administrators",minSize = 0, required=false,maxSize=10000,items=@Field(param="username",style="platformAccountNameStyle"))
  public Object replaceRoster(@PathVariable String enterpriseId,@PathVariable String id,Authentication actor,
      @RequestHeader(value="If-Match",required=false) String version,
      @RequestBody com.abluepoint.summer.sample.authorization.application.permission.PlatformDirectoryService.GroupAdministrators input) {
    return groups.replaceRoster(Domain.enterprise(enterpriseId),actor,version,id,input);
  }
}
