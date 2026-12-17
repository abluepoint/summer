package com.abluepoint.summer.sample.authorization.api.permission;

import com.abluepoint.summer.sample.authorization.application.permission.PlatformUserGroups;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/platform/family-user-groups")
public class FamilyUserGroupController extends PlatformUserGroupController {
  public FamilyUserGroupController(PlatformUserGroups groups) {
    super(groups, PlatformUserGroups.Kind.FAMILY);
  }
}
