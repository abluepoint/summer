package com.abluepoint.summer.sample.identity;

import static com.abluepoint.summer.sample.identity.LocalConsoleIdentityClaims.localSubject;

import com.abluepoint.summer.mvc.annotation.Field;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/profile/devices")
class PersonalDevicesController {
    private final PersonalDevices devices;

    PersonalDevicesController(PersonalDevices devices) {
        this.devices = devices;
    }

    @GetMapping
    ResponseEntity<List<PersonalDevices.Device>> list(Authentication actor, HttpServletRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(devices.list(localSubject(actor), request));
    }

    @PostMapping
    ResponseEntity<Map<String, Boolean>> register(Authentication actor, HttpServletRequest request, HttpServletResponse response) {
        devices.register(localSubject(actor), request, response);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("registered", true));
    }

    @Field(param = "fingerprint", style = "deviceFingerprintStyle")
    @DeleteMapping("/{fingerprint}")
    ResponseEntity<Map<String, Boolean>> remove(Authentication actor, @PathVariable String fingerprint) {
        devices.remove(localSubject(actor), fingerprint);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("removed", true));
    }
}
