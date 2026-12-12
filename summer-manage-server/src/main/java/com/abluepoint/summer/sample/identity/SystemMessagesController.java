package com.abluepoint.summer.sample.identity;

import static com.abluepoint.summer.sample.identity.LocalConsoleIdentityClaims.localSubject;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.validate.FieldValues;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/profile/messages")
class SystemMessagesController {
    private final SystemMessages messages;

    SystemMessagesController(SystemMessages messages) {
        this.messages = messages;
    }

    @GetMapping
    @Field(param = "page", style = "messagePageStyle", required = false)
    ResponseEntity<SystemMessages.Page> list(Authentication actor, FieldValues fields) {
        int page = Objects.requireNonNullElse(fields.get("page", Integer.class), 0);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(messages.list(localSubject(actor), page));
    }

    @PostMapping("/{id}/clear-through")
    @Field(param = "id", style = "requestLongParameterStyle")
    ResponseEntity<Map<String, Boolean>> clearThrough(Authentication actor, @PathVariable long id) {
        messages.clearThrough(localSubject(actor), id);
        return ResponseEntity.ok(Map.of("cleared", true));
    }

    @PostMapping("/{id}/read")
    @Field(param = "id", style = "requestLongParameterStyle")
    ResponseEntity<Map<String, Boolean>> read(Authentication actor, @PathVariable long id) {
        messages.markRead(localSubject(actor), id, false);
        return ResponseEntity.ok(Map.of("read", true));
    }

    @PostMapping("/{id}/read-through")
    @Field(param = "id", style = "requestLongParameterStyle")
    ResponseEntity<Map<String, Boolean>> readThrough(Authentication actor, @PathVariable long id) {
        messages.markRead(localSubject(actor), id, true);
        return ResponseEntity.ok(Map.of("read", true));
    }
}
