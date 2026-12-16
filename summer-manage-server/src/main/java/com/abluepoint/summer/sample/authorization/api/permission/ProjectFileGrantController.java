package com.abluepoint.summer.sample.authorization.api.permission;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.annotation.FieldList;
import com.abluepoint.summer.sample.authorization.application.permission.PermissionManagementGuard;
import com.abluepoint.summer.sample.runtimeconnection.ProjectFileGrants;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import java.util.List;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/platform/file-repositories/{id}/project-files")
public class ProjectFileGrantController {
    private final ProjectFileGrants grants;
    private final PermissionManagementGuard guard;

    public ProjectFileGrantController(ProjectFileGrants grants, PermissionManagementGuard guard) {
        this.grants = grants;
        this.guard = guard;
    }

    @GetMapping
    @Field(param = "id", style = "fileRepositoryIdStyle")
    public List<ProjectFileGrants.Binding> list(@PathVariable String id, Authentication actor) {
        guard.require(Domain.platform(), actor, false);
        return grants.list(id, actor);
    }

    @GetMapping("/options")
    @Field(param = "id", style = "fileRepositoryIdStyle")
    @Field(param = "tenantId", style = "projectFileTenantIdStyle", required = false)
    @Field(param = "enterpriseId", style = "projectFileTenantIdStyle", required = false)
    public ProjectFileGrants.Options options(@RequestParam(required = false) String enterpriseId, Authentication actor) {
        guard.require(Domain.platform(), actor, true);
        var request = ((org.springframework.web.context.request.ServletRequestAttributes)
                org.springframework.web.context.request.RequestContextHolder.currentRequestAttributes()).getRequest();
        String tenantId = request.getParameter("tenantId");
        return grants.options(tenantId == null && enterpriseId == null ? null : selected(tenantId, enterpriseId), actor);
    }

    @PutMapping(consumes = "application/json")
    @Field(param = "id", style = "fileRepositoryIdStyle")
    @Field(param = "tenantId", style = "projectFileTenantIdStyle", required = false)
    @Field(param = "enterpriseId", style = "projectFileTenantIdStyle", required = false)
    @Field(param = "runtimeId", style = "projectFileUuidStyle")
    @Field(param = "projectId", style = "projectFileUuidStyle")
    @Field(param = "expectedVersion", style = "fileStoragePolicyRevisionStyle")
    @FieldList(param = "members", minSize = 0, required = false, maxSize = 10000, items = {
            @Field(param = "username", style = "platformAccountNameStyle"),
            @Field(param = "access", style = "projectFileMemberAccessStyle")
    })
    public ProjectFileGrants.Binding save(@PathVariable String id, @RequestBody Input input, Authentication actor) {
        guard.require(Domain.platform(), actor, true);
        return grants.save(id, selected(input.tenantId(), input.enterpriseId()), input.runtimeId(), input.projectId(),
                input.expectedVersion(), input.members() == null ? List.of() : input.members(), actor);
    }

    private static String selected(String tenant, String legacy) {
        String id = tenant == null ? legacy : tenant;
        if (id == null || id.isBlank() || legacy != null && !legacy.equals(id))
            throw com.abluepoint.summer.common.error.SummerException.withMessage(
                    com.abluepoint.summer.common.error.CommonReturnCode.INVALID_ARGUMENT, "请选择唯一的租户");
        return id;
    }

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record Input(String tenantId, String enterpriseId, String runtimeId, String projectId,
                        long expectedVersion, List<ProjectFileGrants.Member> members) {}
}
