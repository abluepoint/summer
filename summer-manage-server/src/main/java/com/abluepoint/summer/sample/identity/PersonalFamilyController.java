package com.abluepoint.summer.sample.identity;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.sample.family.FamilyService;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import static com.abluepoint.summer.sample.identity.LocalConsoleIdentityClaims.localSubject;

@RestController
@RequestMapping("/api/v1/profile")
class PersonalFamilyController {
    private final FamilyService service;

    PersonalFamilyController(FamilyService service) { this.service = service; }

    record Create(String name) {}
    record Response(String decision) {}

    @GetMapping("/families")
    FamilyService.Inbox list(Authentication actor) {
        return service.inbox(localSubject(actor));
    }

    @PostMapping("/families")
    @Field(param = "name", style = "familyNameStyle")
    FamilyService.Result create(Authentication actor, @RequestBody Create input,
                                @RequestHeader("Idempotency-Key") String key) {
        return service.create(localSubject(actor), input.name(), key);
    }

    @PostMapping("/family-invitations/{invitationId}")
    @Field(param = "invitationId", style = "requestTextStyle")
    @Field(param = "decision", style = "familyResponseStyle")
    FamilyService.Result respond(Authentication actor, @PathVariable String invitationId,
                                  @RequestBody Response input) {
        return service.respond(localSubject(actor), invitationId, "ACCEPT".equals(input.decision()));
    }
}
