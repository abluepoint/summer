package com.abluepoint.summer.sample.identity;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/login/two-step")
@ConditionalOnProperty(prefix = "summer.security.authorization-server", name = "enabled", havingValue = "true")
class TwoStepLoginController {
    record Challenge(List<TwoStepVerification.Factor> factors, boolean emailSent,
                     boolean emailSendFailed, long retryAfterSeconds) {}

    private final TwoStepVerification verification;
    private final LocalTwoStepLogin login;

    TwoStepLoginController(TwoStepVerification verification, LocalTwoStepLogin login) {
        this.verification = verification;
        this.login = login;
    }

    @GetMapping
    ResponseEntity<Challenge> factors(HttpServletRequest request) {
        var factors = verification.loginFactors(LocalTwoStepLogin.pending(request));
        var email = LocalTwoStepLogin.emailDelivery(request);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new Challenge(factors, email.sent(), email.failed(), email.retryAfterSeconds()));
    }

    @PostMapping("/email")
    ResponseEntity<SecurityEmailVerification.Delivery> sendEmail(HttpServletRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(login.sendEmail(request));
    }

    @PostMapping("/cancel")
    ResponseEntity<Void> cancel(HttpServletRequest request) {
        LocalTwoStepLogin.clearPending(request);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }
}
