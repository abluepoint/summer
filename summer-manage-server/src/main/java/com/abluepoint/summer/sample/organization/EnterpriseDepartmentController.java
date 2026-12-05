package com.abluepoint.summer.sample.organization;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.sample.authorization.application.permission.PlatformDirectoryService.*;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/enterprises/{enterpriseId}")
class EnterpriseDepartmentController {
  private final EnterpriseDepartments directory;

  EnterpriseDepartmentController(EnterpriseDepartments directory) {
    this.directory = directory;
  }

  @Field(param = "enterpriseId", style = "requestTextStyle")
  @GetMapping("/departments")
  public Object departments(@PathVariable String enterpriseId, Authentication a) {
    return directory.directory(Domain.enterprise(enterpriseId), a);
  }

  @Field(param = "q", style = "platformDirectoryTextStyle", required = false)
  @Field(param = "departmentId", style = "platformDepartmentIdStyle")
  @Field(param = "enterpriseId", style = "requestTextStyle")
  @GetMapping("/departments/candidates")
  public Object candidates(
      @PathVariable String enterpriseId,
      Authentication a,
      @RequestParam(defaultValue = "") String q,
      @RequestParam String departmentId) {
    return directory.candidates(Domain.enterprise(enterpriseId), a, q, departmentId);
  }

  @Field(param = "id", style = "platformDepartmentIdStyle")
  @Field(param = "enterpriseId", style = "requestTextStyle")
  @GetMapping("/departments/{id}/deletion-impact")
  public Object impact(
      @PathVariable String enterpriseId, Authentication a, @PathVariable String id) {
    return directory.impact(Domain.enterprise(enterpriseId), a, id);
  }

  @Field(param = "name", style = "platformDirectoryTextStyle")
  @Field(param = "parentId", style = "platformDepartmentIdStyle", required = false, nullable = true)
  @Field(param = "sortOrder", style = "platformDepartmentOrderStyle")
  @Field(param = "enabled", style = "booleanStyle")
  @Field(param = "enterpriseId", style = "requestTextStyle")
  @PostMapping("/departments")
  public Object create(
      @PathVariable String enterpriseId,
      Authentication a,
      @RequestBody DepartmentEdit input,
      @RequestHeader(value = "If-Match", required = false) String version) {
    directory.saveDepartment(Domain.enterprise(enterpriseId), a, version, null, input);
    return java.util.Map.of("saved", true);
  }

  @Field(param = "id", style = "platformDepartmentIdStyle")
  @Field(param = "name", style = "platformDirectoryTextStyle")
  @Field(param = "parentId", style = "platformDepartmentIdStyle", required = false, nullable = true)
  @Field(param = "sortOrder", style = "platformDepartmentOrderStyle")
  @Field(param = "enabled", style = "booleanStyle")
  @Field(param = "enterpriseId", style = "requestTextStyle")
  @PutMapping("/departments/{id}")
  public Object edit(
      @PathVariable String enterpriseId,
      Authentication a,
      @PathVariable String id,
      @RequestBody DepartmentEdit input,
      @RequestHeader(value = "If-Match", required = false) String version) {
    directory.saveDepartment(Domain.enterprise(enterpriseId), a, version, id, input);
    return java.util.Map.of("saved", true);
  }

  @Field(param = "id", style = "platformDepartmentIdStyle")
  @Field(param = "enterpriseId", style = "requestTextStyle")
  @DeleteMapping("/departments/{id}")
  public Object delete(
      @PathVariable String enterpriseId,
      Authentication a,
      @PathVariable String id,
      @RequestHeader(value = "If-Match", required = false) String version) {
    directory.delete(Domain.enterprise(enterpriseId), a, version, id);
    return java.util.Map.of("saved", true);
  }

  @Field(param = "id", style = "platformDepartmentIdStyle")
  @Field(param = "username", style = "platformAccountNameStyle")
  @Field(param = "action", style = "platformMembershipActionStyle")
  @Field(
      param = "newPrimaryId",
      style = "platformDepartmentIdStyle",
      required = false,
      nullable = true)
  @Field(param = "enterpriseId", style = "requestTextStyle")
  @PutMapping("/departments/{id}/members/{username}")
  public Object member(
      @PathVariable String enterpriseId,
      Authentication a,
      @PathVariable String id,
      @PathVariable String username,
      @RequestBody MemberEdit input,
      @RequestHeader(value = "If-Match", required = false) String version) {
    directory.member(Domain.enterprise(enterpriseId), a, version, id, username, input);
    return java.util.Map.of("saved", true);
  }
}
