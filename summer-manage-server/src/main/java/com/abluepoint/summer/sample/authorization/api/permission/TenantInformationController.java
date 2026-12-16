package com.abluepoint.summer.sample.authorization.api.permission;

import com.abluepoint.summer.sample.dictionary.AdministrativeAreaOptions;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.sample.authorization.application.permission.ManagedPermissionAccess;
import com.abluepoint.summer.sample.enterprise.EnterpriseInformationService;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import java.util.List;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/enterprises/{enterpriseId}/information")
public class TenantInformationController {
    private final ManagedPermissionAccess access;
    private final EnterpriseInformationService service;
    private final AdministrativeAreaOptions areas;

    public TenantInformationController(ManagedPermissionAccess access, EnterpriseInformationService service, AdministrativeAreaOptions areas) {
        this.access = access;
        this.service = service;
        this.areas = areas;
    }

    @GetMapping
    @Field(param = "enterpriseId", style = "requestTextStyle")
    public EnterpriseInformationService.Row read(@PathVariable String enterpriseId, Authentication actor) {
        access.requireManagement(Domain.tenant(enterpriseId), actor, false);
        return service.information(service.enterpriseId(enterpriseId));
    }

    @GetMapping("/areas")
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "parentId", required = false, style = "divisionIdStyle")
    @Field(param = "level", required = false, style = "enterpriseAreaLevelStyle")
    public List<AdministrativeAreaOptions.Area> areas(@PathVariable String enterpriseId, Authentication actor,
            @RequestParam(required = false) String parentId, @RequestParam(required = false) String level) {
        access.requireManagement(Domain.tenant(enterpriseId), actor, false);
        return areas.list(parentId, level);
    }

    @Transactional
    @PutMapping
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "version", style = "requestLongStyle")
    @Field(param = "name", style = "enterpriseNameStyle")
    @Field(param = "creditCode", style = "enterpriseCreditCodeStyle")
    @Field(param = "registrationNumber", style = "platformDirectoryTextStyle", required = false, nullable = true)
    @Field(param = "legalRepresentative", style = "platformDirectoryTextStyle", required = false, nullable = true)
    @Field(param = "enterpriseType", style = "platformDirectoryTextStyle", required = false, nullable = true)
    @Field(param = "establishedOn", style = "enterpriseDateStyle", required = false, nullable = true)
    @Field(param = "registeredCapital", style = "platformDirectoryTextStyle", required = false, nullable = true)
    @Field(param = "approvedOn", style = "enterpriseDateStyle", required = false, nullable = true)
    @Field(param = "registrationAuthority", style = "platformDirectoryTextStyle", required = false, nullable = true)
    @Field(param = "registrationStatus", style = "platformDirectoryTextStyle", required = false, nullable = true)
    @Field(param = "province", style = "divisionNameStyle")
    @Field(param = "city", style = "divisionNameStyle")
    @Field(param = "district", style = "divisionNameStyle")
    @Field(param = "address", style = "groupDescriptionStyle", required = false, nullable = true)
    public EnterpriseInformationService.Row update(@PathVariable String enterpriseId, Authentication actor,
            @RequestBody EnterpriseInformationController.Input input) {
        access.requireManagement(Domain.tenant(enterpriseId), actor, true);
        return service.update(service.enterpriseId(enterpriseId), input.version(), input.name(), input.registration());
    }
}
