package com.abluepoint.summer.sample.identity;

import static com.abluepoint.summer.sample.identity.LocalConsoleIdentityClaims.localSubject;

import com.abluepoint.summer.mvc.api.RawResponse;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/profile/avatar")
class PersonalAvatarController {
    private final PersonalAvatarService avatars;

    PersonalAvatarController(PersonalAvatarService avatars) {
        this.avatars = avatars;
    }

    @RawResponse
    @GetMapping
    ResponseEntity<byte[]> avatar(Authentication actor) {
        return avatars.read(localSubject(actor)).map(image -> ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .contentType(image.type()).body(image.bytes()))
                .orElseGet(() -> ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build());
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    Map<String, Boolean> upload(Authentication actor, @RequestPart("file") MultipartFile file) {
        avatars.upload(localSubject(actor), file);
        return Map.of("uploaded", true);
    }

    @DeleteMapping
    Map<String, Boolean> delete(Authentication actor) {
        avatars.delete(localSubject(actor));
        return Map.of("deleted", true);
    }

}
