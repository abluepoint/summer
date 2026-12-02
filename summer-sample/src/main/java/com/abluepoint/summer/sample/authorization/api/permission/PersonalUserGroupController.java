package com.abluepoint.summer.sample.authorization.api.permission;

import com.abluepoint.summer.sample.authorization.application.permission.PlatformUserGroups;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/platform/personal-user-groups")
public class PersonalUserGroupController extends PlatformUserGroupController {
  public PersonalUserGroupController(PlatformUserGroups groups) {
    super(groups, PlatformUserGroups.Kind.PERSONAL);
  }
}
