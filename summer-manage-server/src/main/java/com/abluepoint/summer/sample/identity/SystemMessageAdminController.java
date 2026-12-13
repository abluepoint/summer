package com.abluepoint.summer.sample.identity;

import static com.abluepoint.summer.sample.identity.LocalConsoleIdentityClaims.localSubject;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.validate.FieldValues;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/platform/system-messages")
class SystemMessageAdminController {
    private final SystemMessages messages;

    SystemMessageAdminController(SystemMessages messages) {
        this.messages = messages;
    }

    @GetMapping
    @Field(param = "page", style = "messagePageStyle", required = false)
    ResponseEntity<SystemMessages.SentPage> history(FieldValues fields) {
        int page = Objects.requireNonNullElse(fields.get("page", Integer.class), 0);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(messages.history(page));
    }

    @DeleteMapping("/{id}")
    @Field(param = "id", style = "messageIdStyle")
    Map<String, Boolean> delete(@PathVariable long id) {
        messages.deleteHistory(id, false);
        return Map.of("deleted", true);
    }

    @DeleteMapping
    @Field(param = "throughId", style = "messageIdStyle")
    Map<String, Boolean> deleteAll(FieldValues fields) {
        messages.deleteHistory(fields.get("throughId", Long.class), true);
        return Map.of("deleted", true);
    }

    @GetMapping("/recipients")
    @Field(param = "keyword", style = "messageKeywordStyle", required = false)
    ResponseEntity<List<SystemMessages.Recipient>> recipients(FieldValues fields) {
        String keyword = Objects.requireNonNullElse(fields.get("keyword", String.class), "");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(messages.recipients(keyword.strip()));
    }

    @PostMapping
    @Field(param = "accountId", style = "requestLongParameterStyle")
    @Field(param = "title", style = "messageTitleStyle")
    @Field(param = "content", style = "messageContentStyle")
    Map<String, Boolean> send(Authentication actor, FieldValues fields) {
        messages.send(localSubject(actor), fields.get("accountId", Long.class),
                fields.get("title", String.class).strip(), fields.get("content", String.class).strip());
        return Map.of("sent", true);
    }
}
