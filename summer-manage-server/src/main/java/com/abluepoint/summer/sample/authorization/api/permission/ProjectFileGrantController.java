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
    @Field(param = "enterpriseId", style = "projectFileEnterpriseIdStyle", required = false)
    public ProjectFileGrants.Options options(@RequestParam(required = false) String enterpriseId, Authentication actor) {
        guard.require(Domain.platform(), actor, true);
        return grants.options(enterpriseId, actor);
    }

    @PutMapping(consumes = "application/json")
    @Field(param = "id", style = "fileRepositoryIdStyle")
    @Field(param = "enterpriseId", style = "projectFileEnterpriseIdStyle")
    @Field(param = "runtimeId", style = "projectFileUuidStyle")
    @Field(param = "projectId", style = "projectFileUuidStyle")
    @Field(param = "expectedVersion", style = "fileStoragePolicyRevisionStyle")
    @FieldList(param = "members", minSize = 0, required = false, maxSize = 10000, items = {
            @Field(param = "username", style = "platformAccountNameStyle"),
            @Field(param = "access", style = "projectFileMemberAccessStyle")
    })
    public ProjectFileGrants.Binding save(@PathVariable String id, @RequestBody Input input, Authentication actor) {
        guard.require(Domain.platform(), actor, true);
        return grants.save(id, input.enterpriseId(), input.runtimeId(), input.projectId(),
                input.expectedVersion(), input.members() == null ? List.of() : input.members(), actor);
    }

    public record Input(String enterpriseId, String runtimeId, String projectId, long expectedVersion,
                        List<ProjectFileGrants.Member> members) {}
}
