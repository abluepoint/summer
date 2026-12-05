package com.abluepoint.summer.sample.identity;

import static com.abluepoint.summer.sample.identity.LocalConsoleIdentityClaims.localSubject;

import com.abluepoint.summer.mvc.annotation.Field;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/profile/two-step-verification")
class PersonalTwoStepVerificationController {
    private final TwoStepVerification verification;

    PersonalTwoStepVerificationController(TwoStepVerification verification) {
        this.verification = verification;
    }

    @GetMapping
    ResponseEntity<TwoStepVerification.State> state(Authentication actor) {
        return noStore(verification.state(localSubject(actor)));
    }

    @Field(param = "currentPassword", name = "当前密码", style = "personalCurrentPasswordStyle")
    @PostMapping("/email/code")
    ResponseEntity<SecurityEmailVerification.Delivery> sendEmail(Authentication actor, @RequestBody Password request) {
        return noStore(verification.sendSettingsEmail(localSubject(actor), request.currentPassword()));
    }

    @Field(param = "currentPassword", name = "当前密码", style = "personalCurrentPasswordStyle")
    @Field(param = "verificationCode", name = "验证码", style = "personalSecurityEmailCodeStyle")
    @Field(param = "enabled", name = "启用状态", style = "personalTwoStepEnabledStyle")
    @PutMapping("/email")
    ResponseEntity<TwoStepVerification.State> saveEmail(Authentication actor, @RequestBody Change request) {
        return noStore(verification.saveEmail(localSubject(actor), request.currentPassword(),
                request.enabled(), request.verificationCode()));
    }

    @Field(param = "currentPassword", name = "当前密码", style = "personalCurrentPasswordStyle")
    @PostMapping("/authenticator/setup")
    ResponseEntity<TwoStepVerification.Setup> startSetup(Authentication actor, @RequestBody Password request) {
        return noStore(verification.startAuthenticatorSetup(localSubject(actor), request.currentPassword()));
    }

    @Field(param = "currentPassword", name = "当前密码", style = "personalCurrentPasswordStyle")
    @Field(param = "verificationCode", name = "验证码", style = "personalSecurityEmailCodeStyle")
    @Field(param = "enabled", name = "启用状态", style = "personalTwoStepEnabledStyle")
    @PutMapping("/authenticator")
    ResponseEntity<TwoStepVerification.State> saveAuthenticator(Authentication actor, @RequestBody Change request) {
        return noStore(verification.saveAuthenticator(localSubject(actor), request.currentPassword(),
                request.enabled(), request.verificationCode()));
    }

    private static <T> ResponseEntity<T> noStore(T result) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }

    record Password(String currentPassword) {
        @Override public String toString() { return "Password[redacted]"; }
    }

    record Change(String currentPassword, String verificationCode, boolean enabled) {
        @Override public String toString() { return "Change[redacted]"; }
    }
}
