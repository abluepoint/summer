package com.abluepoint.summer.sample.authorization.api.permission;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.sample.family.FamilyService;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/tenants/{tenantId}/family")
public class FamilyController {
    private final FamilyService service;

    public FamilyController(FamilyService service) { this.service = service; }

    @GetMapping
    @Field(param = "tenantId", style = "projectFileTenantIdStyle")
    public FamilyService.Snapshot read(@PathVariable String tenantId, Authentication actor) {
        return service.read(tenantId, actor);
    }

    @PostMapping("/self")
    @Field(param = "tenantId", style = "projectFileTenantIdStyle")
    @Field(param = "version", style = "requestLongStyle")
    @Field(param = "action", style = "familyActionStyle")
    @Field(param = "value", style = "platformAccountNameStyle", required = false)
    public FamilyService.Result self(@PathVariable String tenantId, Authentication actor,
            @RequestBody FamilyService.Command command, @RequestHeader("Idempotency-Key") String key) {
        return service.change(tenantId, actor, "self", command, key);
    }

    @PostMapping("/manage")
    @Field(param = "tenantId", style = "projectFileTenantIdStyle")
    @Field(param = "version", style = "requestLongStyle")
    @Field(param = "action", style = "familyActionStyle")
    @Field(param = "value", style = "platformAccountNameStyle", required = false)
    public FamilyService.Result manage(@PathVariable String tenantId, Authentication actor,
            @RequestBody FamilyService.Command command, @RequestHeader("Idempotency-Key") String key) {
        return service.change(tenantId, actor, "manage", command, key);
    }

    @PostMapping("/owner")
    @Field(param = "tenantId", style = "projectFileTenantIdStyle")
    @Field(param = "version", style = "requestLongStyle")
    @Field(param = "action", style = "familyActionStyle")
    @Field(param = "value", style = "platformAccountNameStyle", required = false)
    public FamilyService.Result owner(@PathVariable String tenantId, Authentication actor,
            @RequestBody FamilyService.Command command, @RequestHeader("Idempotency-Key") String key) {
        return service.change(tenantId, actor, "owner", command, key);
    }
}
