package com.abluepoint.summer.sample.authorization.api.permission;

import com.abluepoint.summer.sample.dictionary.AdministrativeAreaOptions;
import com.abluepoint.summer.sample.dictionary.AdministrativeAreaOptions.Area;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.request.RequestIdAccessor;
import com.abluepoint.summer.sample.authorization.application.permission.PermissionManagementGuard;
import com.abluepoint.summer.sample.enterprise.EnterpriseInformationService;
import com.abluepoint.summer.sample.enterprise.EnterpriseRegistration;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/platform/enterprise-information")
public class EnterpriseInformationController {
    private final EnterpriseInformationService service;
    private final PermissionManagementGuard guard;
    private final RequestIdAccessor requestId;
    private final AdministrativeAreaOptions areas;
    private final jakarta.servlet.http.HttpServletRequest request;

    public EnterpriseInformationController(EnterpriseInformationService service, PermissionManagementGuard guard,
                                         RequestIdAccessor requestId, AdministrativeAreaOptions areas, jakarta.servlet.http.HttpServletRequest request) {
        this.service = service;
        this.guard = guard;
        this.requestId = requestId;
        this.areas = areas;
        this.request = request;
    }

    public record Input(String name, Long version,
            String creditCode,
            String registrationNumber,
            String legalRepresentative,
            String enterpriseType,
            LocalDate establishedOn,
            String registeredCapital,
            LocalDate approvedOn,
            String registrationAuthority,
            String registrationStatus,
            String province,
            String city,
            String district,
            String address) {
        EnterpriseRegistration registration() {
            return new EnterpriseRegistration(creditCode, registrationNumber, legalRepresentative, enterpriseType,
                    establishedOn, registeredCapital, approvedOn, registrationAuthority, registrationStatus,
                    province.strip(), city.strip(), district.strip(), address);
        }
    }

    @GetMapping
    public List<EnterpriseInformationService.Row> list(Authentication actor) {
        guard.require(Domain.platform(), actor, false);
        return service.list();
    }

    // Existing grants reference the Java handler signature.
    @GetMapping("/areas")
    @Field(param = "parentId", required = false, style = "divisionIdStyle")
    @Field(param = "level", style = "enterpriseAreaLevelStyle", required = false)
    public List<Area> areas(Authentication actor) {
        guard.require(Domain.platform(), actor, false);
        String parent = request.getParameter("parentId");
        String level = request.getParameter("level");
        return areas.list(parent, level);
    }

    @PostMapping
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
    public EnterpriseInformationService.Row create(Authentication actor, @RequestBody Input input) {
        guard.require(Domain.platform(), actor, true);
        return service.create(input.name(), input.registration(), actor.getName(), requestId.currentRequestId());
    }

    @PostMapping("/{id}/disable")
    @Field(param = "id", style = "platformDepartmentIdStyle")
    @Field(param = "version", style = "requestLongParameterStyle")
    public EnterpriseInformationService.Row disable(Authentication actor, @PathVariable String id, @RequestParam long version) {
        guard.require(Domain.platform(), actor, true);
        return service.disable(id, version, actor.getName(), requestId.currentRequestId());
    }

    @DeleteMapping("/{id}")
    @Field(param = "id", style = "platformDepartmentIdStyle")
    @Field(param = "version", style = "requestLongParameterStyle")
    public Map<String, Boolean> delete(Authentication actor, @PathVariable String id, @RequestParam long version) {
        guard.require(Domain.platform(), actor, true);
        service.delete(id, version, actor.getName(), requestId.currentRequestId());
        return Map.of("deleted", true);
    }

    @PutMapping("/{id}")
    @Field(param = "id", style = "platformDepartmentIdStyle")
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
    public EnterpriseInformationService.Row update(Authentication actor, @PathVariable String id, @RequestBody Input input) {
        guard.require(Domain.platform(), actor, true);
        return service.update(id, input.version(), input.name(), input.registration());
    }
}
