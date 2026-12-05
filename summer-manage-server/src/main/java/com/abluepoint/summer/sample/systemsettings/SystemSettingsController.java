package com.abluepoint.summer.sample.systemsettings;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.validate.FieldValues;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/platform/system-settings")
class SystemSettingsController {
    private final SystemSettings settings;

    SystemSettingsController(SystemSettings settings) {
        this.settings = settings;
    }

    @GetMapping
    ResponseEntity<SystemSettings.Settings> settings() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(settings.settings());
    }

    @PutMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Field(param = "name", style = "systemNameStyle")
    @Field(param = "filingInformation", style = "systemFilingInformationStyle")
    @Field(param = "revision", style = "fileStoragePolicyRevisionStyle")
    @Field(param = "removeLogo", style = "systemLogoRemovalStyle", required = false)
    SystemSettings.Settings save(FieldValues fields, @RequestPart(required = false, name = "logo") MultipartFile logo) {
        return settings.save(fields.get("name", String.class), fields.get("filingInformation", String.class),
                fields.get("revision", Long.class), logo, Boolean.TRUE.equals(fields.get("removeLogo", Boolean.class)));
    }
}
