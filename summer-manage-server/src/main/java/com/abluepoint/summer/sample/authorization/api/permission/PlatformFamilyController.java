package com.abluepoint.summer.sample.authorization.api.permission;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.sample.family.FamilyService;
import com.abluepoint.summer.sample.family.PlatformFamilies;
import java.util.List;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/platform/family-information")
public class PlatformFamilyController {
    private final PlatformFamilies families;

    public PlatformFamilyController(PlatformFamilies families) { this.families = families; }

    @GetMapping
    public List<PlatformFamilies.Row> list(Authentication actor) { return families.list(actor); }

    @GetMapping("/candidates")
    @Field(param = "q", style = "platformDirectoryTextStyle", required = false)
    public List<PlatformFamilies.Account> candidates(Authentication actor, @RequestParam(defaultValue = "") String q) {
        return families.candidates(actor, q);
    }

    @GetMapping("/{tenantId}/members")
    @Field(param = "tenantId", style = "projectFileTenantIdStyle")
    public List<PlatformFamilies.MemberView> members(Authentication actor, @PathVariable String tenantId) {
        return families.members(actor, tenantId);
    }

    @PostMapping
    @Field(param = "owner", style = "platformAccountNameStyle")
    @Field(param = "name", style = "familyNameStyle")
    public FamilyService.Result create(Authentication actor, @RequestBody PlatformFamilies.Create input,
                                       @RequestHeader("Idempotency-Key") String key) {
        return families.create(actor, input, key);
    }

    @PutMapping("/{tenantId}")
    @Field(param = "tenantId", style = "projectFileTenantIdStyle")
    @Field(param = "name", style = "familyNameStyle")
    @Field(param = "status", style = "activeStatusStyle")
    @Field(param = "version", style = "requestLongStyle")
    public FamilyService.Result update(Authentication actor, @PathVariable String tenantId,
                                       @RequestBody PlatformFamilies.Edit input) {
        return families.update(actor, tenantId, input);
    }

    @PutMapping("/{tenantId}/owner")
    @Field(param = "tenantId", style = "projectFileTenantIdStyle")
    @Field(param = "memberId", style = "requestTextStyle")
    @Field(param = "version", style = "requestLongStyle")
    public FamilyService.Result owner(Authentication actor, @PathVariable String tenantId,
                                      @RequestBody PlatformFamilies.Owner input) {
        return families.owner(actor, tenantId, input);
    }
}
