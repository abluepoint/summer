package com.abluepoint.summer.sample.member;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.sample.authorization.application.permission.PlatformDirectoryService.AddAdministrator;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/enterprises/{enterpriseId}")
class EnterpriseRosterController {
  private final EnterpriseRoster directory;

  EnterpriseRosterController(EnterpriseRoster directory) {
    this.directory = directory;
  }

  @Field(param = "enterpriseId", style = "requestTextStyle")
  @GetMapping("/user-roster")
  public Object roster(@PathVariable String enterpriseId, Authentication a) {
    return directory.roster(Domain.enterprise(enterpriseId), a);
  }

  @Field(param = "q", style = "platformDirectoryTextStyle", required = false)
  @Field(param = "enterpriseId", style = "requestTextStyle")
  @GetMapping("/user-roster/candidates")
  public Object personal(
      @PathVariable String enterpriseId,
      Authentication a,
      @RequestParam(defaultValue = "") String q) {
    return directory.candidates(Domain.enterprise(enterpriseId), a, q);
  }

  @Field(param = "username", style = "platformAccountNameStyle")
  @Field(
      param = "displayName",
      style = "platformDirectoryTextStyle",
      required = false,
      nullable = true)
  @Field(param = "enterpriseId", style = "requestTextStyle")
  @PostMapping("/user-roster")
  public Object add(
      @PathVariable String enterpriseId,
      Authentication a,
      @RequestBody AddAdministrator input,
      @RequestHeader(value = "If-Match", required = false) String version) {
    directory.add(
        Domain.enterprise(enterpriseId), a, version, input.username(), input.displayName());
    return java.util.Map.of("saved", true);
  }

  @Field(param = "username", style = "platformAccountNameStyle")
  @Field(param = "enterpriseId", style = "requestTextStyle")
  @DeleteMapping("/user-roster/{username}")
  public Object remove(
      @PathVariable String enterpriseId,
      Authentication a,
      @PathVariable String username,
      @RequestHeader(value = "If-Match", required = false) String version) {
    directory.remove(Domain.enterprise(enterpriseId), a, version, username);
    return java.util.Map.of("saved", true);
  }
}
