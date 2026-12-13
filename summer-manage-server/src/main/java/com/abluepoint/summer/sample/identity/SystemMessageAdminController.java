package com.abluepoint.summer.sample.identity;

import static com.abluepoint.summer.sample.identity.LocalConsoleIdentityClaims.localSubject;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.validate.FieldValues;
import com.abluepoint.summer.sample.operationlog.Logable;
import com.abluepoint.summer.sample.operationlog.OperationLog;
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
    private static final String TABLE = "summer_system_message";
    private static final String SEND = "send_log_id";
    private static final String DELETE = "history_delete_log_id";

    private final SystemMessages messages;
    private final OperationLog log;

    SystemMessageAdminController(SystemMessages messages, OperationLog log) {
        this.log = log;
        this.messages = messages;
    }

    @GetMapping
    @Field(param = "page", style = "messagePageStyle", required = false)
    ResponseEntity<SystemMessages.SentPage> history(FieldValues fields) {
        int page = Objects.requireNonNullElse(fields.get("page", Integer.class), 0);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(messages.history(page));
    }

    @DeleteMapping("/{id}")
    @Logable(table = TABLE, field = DELETE)
    @Field(param = "id", style = "messageIdStyle")
    Map<String, Boolean> delete(@PathVariable long id) {
        log.write(TABLE, DELETE, serial -> messages.deleteHistory(id, false, serial));
        return Map.of("deleted", true);
    }

    @DeleteMapping
    @Logable(table = TABLE, field = DELETE)
    @Field(param = "throughId", style = "messageIdStyle")
    Map<String, Boolean> deleteAll(FieldValues fields) {
        log.write(TABLE, DELETE, serial -> messages.deleteHistory(fields.get("throughId", Long.class), true, serial));
        return Map.of("deleted", true);
    }

    @GetMapping("/recipients")
    @Field(param = "keyword", style = "messageKeywordStyle", required = false)
    ResponseEntity<List<SystemMessages.Recipient>> recipients(FieldValues fields) {
        String keyword = Objects.requireNonNullElse(fields.get("keyword", String.class), "");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(messages.recipients(keyword.strip()));
    }

    @PostMapping
    @Logable(table = TABLE, field = SEND)
    @Field(param = "accountId", style = "requestLongParameterStyle")
    @Field(param = "title", style = "messageTitleStyle")
    @Field(param = "content", style = "messageContentStyle")
    Map<String, Boolean> send(Authentication actor, FieldValues fields) {
        log.write(TABLE, SEND, serial -> messages.send(localSubject(actor), fields.get("accountId", Long.class),
                fields.get("title", String.class).strip(), fields.get("content", String.class).strip(), serial));
        return Map.of("sent", true);
    }
}
