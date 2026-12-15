package com.abluepoint.summer.sample.runtimeconnection;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.annotation.FieldList;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/enterprises/{enterpriseId}/runtime-connections/{runtimeId}/access")
@PreAuthorize("isAuthenticated()")
class RuntimeAccessController {
    private final RuntimeAccess access;

    RuntimeAccessController(RuntimeAccess access) {
        this.access = access;
    }

    @GetMapping
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "runtimeId", style = "applicationIdStyle")
    RuntimeAccess.Selection get(@PathVariable String enterpriseId, @PathVariable String runtimeId, Authentication actor) {
        return access.get(enterpriseId, runtimeId, actor);
    }

    @PutMapping(consumes = "application/json")
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "runtimeId", style = "applicationIdStyle")
    @Field(param = "version", style = "fileStoragePolicyRevisionStyle")
    @FieldList(param = "members", minSize = 0, maxSize = 10000,
            items = @Field(param = "id", style = "platformDepartmentIdStyle"))
    @FieldList(param = "groups", minSize = 0, maxSize = 10000,
            items = @Field(param = "id", style = "platformDepartmentIdStyle"))
    RuntimeAccess.Selection save(@PathVariable String enterpriseId, @PathVariable String runtimeId,
                                 @RequestBody RuntimeAccess.Input input, Authentication actor) {
        return access.save(enterpriseId, runtimeId, input, actor);
    }
}
