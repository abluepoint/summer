package com.abluepoint.summer.sample.identity;

import static com.abluepoint.summer.sample.identity.LocalConsoleIdentityClaims.localSubject;

import com.abluepoint.summer.mvc.api.RawResponse;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.time.Instant;
import java.util.function.BooleanSupplier;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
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

    private final SystemMessageStream stream;
    private final SessionStreamAccess sessions;
    private final LocalConsoleIdentityClaims claims;

    SystemMessagesController(SystemMessages messages, SystemMessageStream stream,
                             SessionStreamAccess sessions, LocalConsoleIdentityClaims claims) {
        this.stream = stream;
        this.sessions = sessions;
        this.claims = claims;
        this.messages = messages;
    }

    @GetMapping(value = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @RawResponse
    ResponseEntity<SseEmitter> events(
            Authentication actor, HttpServletRequest request) throws IOException {
        long account = messages.accountId(localSubject(actor));
        var valid = sessions.capture(request, actor);
        var expiry = ((JwtAuthenticationToken) actor)
                .getToken().getExpiresAt();
        BooleanSupplier active = () -> (expiry == null || expiry.isAfter(Instant.now()))
                && valid.getAsBoolean() && claims.credentialsCurrent(actor);
        if (!active.getAsBoolean()) throw new AccessDeniedException("Inactive session");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("X-Accel-Buffering", "no")
                .body(stream.subscribe(account, active));
    }

    @GetMapping
    @Field(param = "page", style = "messagePageStyle", required = false)
    ResponseEntity<SystemMessages.Page> list(Authentication actor, FieldValues fields) {
        int page = Objects.requireNonNullElse(fields.get("page", Integer.class), 0);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(messages.list(localSubject(actor), page));
    }

    @DeleteMapping("/{id}")
    @Field(param = "id", style = "messageIdStyle")
    Map<String, Boolean> delete(Authentication actor, @PathVariable long id) {
        messages.clear(localSubject(actor), id, false);
        return Map.of("deleted", true);
    }

    @PostMapping("/{id}/clear-through")
    @Field(param = "id", style = "messageIdStyle")
    ResponseEntity<Map<String, Boolean>> clearThrough(Authentication actor, @PathVariable long id) {
        messages.clear(localSubject(actor), id, true);
        return ResponseEntity.ok(Map.of("cleared", true));
    }

    @PostMapping("/{id}/clear-read-through")
    @Field(param = "id", style = "messageIdStyle")
    ResponseEntity<Map<String, Boolean>> clearReadThrough(Authentication actor, @PathVariable long id) {
        messages.clearReadThrough(localSubject(actor), id);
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
