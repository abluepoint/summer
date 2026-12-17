package com.abluepoint.summer.sample.authorization.api.permission;

import com.abluepoint.summer.mvc.request.RequestIdAccessor;
import com.abluepoint.summer.sample.authorization.application.permission.*;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/platform/family/roles")
public class FamilyRoleController extends PersonalRoleController {
  public FamilyRoleController(ManagedRoleService roles, PermissionManagementGuard guard, RequestIdAccessor requests) {
    super(roles, guard, requests, PlatformUserGroups.Kind.FAMILY);
  }
}
