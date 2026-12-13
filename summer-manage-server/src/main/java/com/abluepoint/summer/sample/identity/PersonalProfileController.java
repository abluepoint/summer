package com.abluepoint.summer.sample.identity;

import static com.abluepoint.summer.sample.identity.LocalConsoleIdentityClaims.localSubject;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.validate.FieldValues;
import com.abluepoint.summer.sample.dictionary.AdministrativeAreaOptions;
import com.abluepoint.summer.sample.dictionary.BusinessDictionaryOptions;
import com.abluepoint.summer.sample.catalog.PublishedDictionaryOptions.Option;
import com.abluepoint.summer.mvc.annotation.FieldContract;
import com.abluepoint.summer.sample.identity.AuthUserService.PersonalProfile;
import com.abluepoint.summer.sample.identity.AuthUserService.SecurityContacts;
import com.abluepoint.summer.sample.identity.AuthUserService.SelfProfileDetails;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.error.SampleTransportReturnCode;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/profile")
class PersonalProfileController {
    private final BusinessDictionaryOptions options;
    private final AuthUserService users;
    private final SessionIndexService sessions;
    private final AdministrativeAreaOptions areaOptions;
    private final PersonalIdentityVerification identityVerification;

    PersonalProfileController(AuthUserService users, ObjectProvider<SessionIndexService> sessions,
                              AdministrativeAreaOptions areaOptions, PersonalIdentityVerification identityVerification,
                              BusinessDictionaryOptions options) {
        this.options = options;
        this.users = users;
        this.sessions = sessions.getIfAvailable();
        this.areaOptions = areaOptions;
        this.identityVerification = identityVerification;
    }

    @GetMapping
    ResponseEntity<PersonalProfile<SelfProfileDetails>> profile(Authentication actor) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(users.profile(localSubject(actor)));
    }

    @GetMapping("/identity-verification")
    ResponseEntity<PersonalIdentityVerification.State> identityVerification(Authentication actor) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(identityVerification.state(localSubject(actor)));
    }

    @PostMapping(value = "/identity-verification", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<PersonalIdentityVerification.State> submitIdentityVerification(Authentication actor,
            @RequestPart("portrait") MultipartFile portrait, @RequestPart("emblem") MultipartFile emblem) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(identityVerification.submit(localSubject(actor), portrait, emblem));
    }

    @GetMapping("/business-options")
    @FieldContract
    ResponseEntity<Map<String, List<Option>>> businessOptions(Authentication actor) {
        localSubject(actor);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(options.read());
    }

    @GetMapping("/areas")
    @Field(param = "parentId", required = false, style = "divisionIdStyle")
    @Field(param = "level", required = false, style = "enterpriseAreaLevelStyle")
    List<AdministrativeAreaOptions.Area> areas(Authentication actor,
            @RequestParam(required = false) String parentId, @RequestParam(required = false) String level) {
        localSubject(actor);
        return areaOptions.list(parentId, level);
    }

    @Field(param = "nickname", name = "昵称", style = "personalProfileTextStyle", nullable = true)
    @Field(param = "region", name = "国家/地区", style = "personalProfileTextStyle", nullable = true)
    @Field(param = "location", name = "所在区域", style = "personalProfileTextStyle", nullable = true)
    @Field(param = "address", name = "具体地址", style = "personalProfileTextStyle", nullable = true)
    @Field(param = "bio", name = "个人简介", style = "personalProfileTextStyle", nullable = true)
    @Field(param = "gender", style = "personalProfileGenderStyle", required = false, nullable = true)
    @Field(param = "birthday", style = "personalProfileBirthdayStyle", required = false, nullable = true)
    @PutMapping
    ResponseEntity<PersonalProfile<SelfProfileDetails>> save(Authentication actor, @RequestBody PersonalDetails details) {
        // The registered resource identity includes the handler's original parameter types.
        var request = ((ServletRequestAttributes) RequestContextHolder.currentRequestAttributes()).getRequest();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(users.saveProfile(localSubject(actor), details, FieldValues.from(request)));
    }

    @Field(param = "currentPassword", name = "当前密码", style = "personalCurrentPasswordStyle")
    @Field(param = "newPassword", name = "新密码", style = "personalNewPasswordStyle")
    @PostMapping("/password")
    ResponseEntity<Map<String, Boolean>> changePassword(Authentication actor, @RequestBody PasswordChange change) {
        users.changePassword(localSubject(actor), change.currentPassword(), change.newPassword());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("changed", true));
    }

    @GetMapping("/security-contacts")
    ResponseEntity<SecurityContacts> securityContacts(Authentication actor) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(users.securityContacts(localSubject(actor)));
    }

    @Field(param = "currentPassword", name = "当前密码", style = "personalCurrentPasswordStyle")
    @Field(param = "securityPhone", name = "安全手机", style = "personalSecurityPhoneStyle", nullable = true)
    @PutMapping("/security-contacts/phone")
    ResponseEntity<SecurityContacts> saveSecurityPhone(Authentication actor, @RequestBody SecurityPhoneChange change) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(users.saveSecurityPhone(localSubject(actor), change.currentPassword(), change.securityPhone()));
    }

    @Field(param = "currentPassword", name = "当前密码", style = "personalCurrentPasswordStyle")
    @Field(param = "securityEmail", name = "安全邮箱", style = "personalSecurityEmailStyle", nullable = true)
    @Field(param = "verificationCode", name = "邮箱验证码", style = "personalSecurityEmailCodeStyle", required = false)
    @PutMapping("/security-contacts/email")
    ResponseEntity<SecurityContacts> saveSecurityEmail(Authentication actor, @RequestBody SecurityEmailChange change) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(users.saveSecurityEmail(localSubject(actor), change.currentPassword(), change.securityEmail(),
                        change.verificationCode()));
    }

    @Field(param = "currentPassword", name = "当前密码", style = "personalCurrentPasswordStyle")
    @Field(param = "securityEmail", name = "安全邮箱", style = "personalSecurityEmailStyle")
    @PostMapping("/security-contacts/email/verification-code")
    ResponseEntity<SecurityEmailVerification.Delivery> sendSecurityEmailCode(Authentication actor,
            @RequestBody SecurityEmailCodeRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(users.sendSecurityEmailCode(localSubject(actor), request.currentPassword(), request.securityEmail()));
    }

    @GetMapping("/sessions")
    ResponseEntity<SessionIndexPage> sessions(Authentication actor, HttpServletRequest request) {
        var username = localSubject(actor);
        var result = sessions == null ? new SessionIndexPage("UNAVAILABLE", List.of())
                : sessions.personalSessions(username, actor, request);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }

    @Field(param = "reference", style = "sessionReferenceStyle")
    @DeleteMapping("/sessions/{reference}")
    ResponseEntity<SessionIndexOperation> revokeSession(Authentication actor, @PathVariable String reference) {
        var username = localSubject(actor);
        if (sessions == null)
            throw SummerException.withMessage(SampleTransportReturnCode.SESSION_STORE_UNAVAILABLE, "登录会话服务暂不可用");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(sessions.revokePersonal(reference, username));
    }

    record PasswordChange(String currentPassword, String newPassword) {
        @Override public String toString() { return "PasswordChange[redacted]"; }
    }

    record SecurityPhoneChange(String currentPassword, String securityPhone) {
        @Override public String toString() { return "SecurityPhoneChange[redacted]"; }
    }

    record SecurityEmailChange(String currentPassword, String securityEmail, String verificationCode) {
        @Override public String toString() { return "SecurityEmailChange[redacted]"; }
    }

    record SecurityEmailCodeRequest(String currentPassword, String securityEmail) {
        @Override public String toString() { return "SecurityEmailCodeRequest[redacted]"; }
    }
}
