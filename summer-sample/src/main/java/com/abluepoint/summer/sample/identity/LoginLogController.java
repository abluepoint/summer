package com.abluepoint.summer.sample.identity;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.validate.FieldValues;
import java.util.Objects;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/platform/login-logs")
class LoginLogController {
    private final LoginLogs logs;

    LoginLogController(LoginLogs logs) {
        this.logs = logs;
    }

    @GetMapping
    @Field(param = "keyword", style = "loginLogKeywordStyle", required = false)
    @Field(param = "result", style = "loginLogResultStyle", required = false)
    @Field(param = "page", style = "loginLogPageStyle", required = false)
    @Field(param = "size", style = "loginLogSizeStyle", required = false)
    ResponseEntity<LoginLogs.Page> search(FieldValues fields) {
        String result = fields.get("result", String.class);
        var response = logs.search(Objects.requireNonNullElse(fields.get("keyword", String.class), ""),
                result == null ? null : LoginLog.Result.valueOf(result),
                Objects.requireNonNullElse(fields.get("page", Integer.class), 0),
                Objects.requireNonNullElse(fields.get("size", Integer.class), 20));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
    }
}
