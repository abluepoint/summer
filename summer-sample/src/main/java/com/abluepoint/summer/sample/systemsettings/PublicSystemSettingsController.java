package com.abluepoint.summer.sample.systemsettings;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.api.RawResponse;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(SystemSettings.PUBLIC_PATH)
class PublicSystemSettingsController {
    private final SystemSettings settings;

    PublicSystemSettingsController(SystemSettings settings) {
        this.settings = settings;
    }

    @GetMapping
    ResponseEntity<SystemSettings.Branding> branding() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(settings.branding());
    }

    @RawResponse
    @GetMapping("/logo")
    @Field(param = "revision", style = "fileStoragePolicyRevisionStyle", required = false)
    ResponseEntity<byte[]> logo() {
        byte[] png = settings.logo();
        return png == null
                ? ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build()
                : ResponseEntity.ok().cacheControl(CacheControl.noStore())
                        .header("X-Content-Type-Options", "nosniff")
                        .contentType(MediaType.IMAGE_PNG).body(png);
    }
}
