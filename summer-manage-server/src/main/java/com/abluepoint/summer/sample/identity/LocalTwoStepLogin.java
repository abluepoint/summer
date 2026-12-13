package com.abluepoint.summer.sample.identity;

import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.security.autoconfigure.SummerFormAuthentication;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.Serializable;
import java.time.Duration;
import java.time.Instant;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(prefix = "summer.security.authorization-server", name = "enabled", havingValue = "true")
class LocalTwoStepLogin implements SummerFormAuthentication {
    private static final String TWO_STEP_ACTION = LocalTwoStepLogin.class.getName() + ".action";
    private static final String PENDING = LocalTwoStepLogin.class.getName() + ".pending";
    private static final String EMAIL_DELIVERY = LocalTwoStepLogin.class.getName() + ".emailDelivery";
    private final TwoStepVerification verification;
    private final LoginLogs loginLogs;

    record EmailDelivery(boolean sent, boolean failed, Instant retryAt) implements Serializable {
        long retryAfterSeconds() {
            return Math.max(0, (Duration.between(Instant.now(), retryAt).toMillis() + 999) / 1000);
        }
    }

    LocalTwoStepLogin(TwoStepVerification verification, LoginLogs loginLogs) {
        this.verification = verification;
        this.loginLogs = loginLogs;
    }

    @Override
    public Authentication authenticate(HttpServletRequest request, AuthenticationManager passwords, Authentication submitted) {
        String method = request.getParameter("twoStepMethod");
        if (method != null) return continueLogin(request, submitted, method);
        clearPending(request);
        Authentication authenticated = passwords.authenticate(submitted);
        boolean rememberMe = "true".equals(request.getParameter("rememberMe"));
        if (authenticated.getPrincipal() instanceof AuthUserService.LocalLoginUser user) {
            var pending = verification.afterPassword(user, rememberMe);
            if (pending != null) {
                var session = request.getSession();
                request.changeSessionId();
                session.setAttribute(PENDING, pending);
                if (pending.emailEnabled()) {
                    try {
                        sendEmail(request);
                    } catch (SummerException | DataAccessException unavailable) {
                        // An email failure leaves the challenge open for a resend or another enrolled factor.
                        if (pending.equals(pending(request)))
                            session.setAttribute(EMAIL_DELIVERY, new EmailDelivery(false, true, Instant.EPOCH));
                    }
                }
                throw challenge(request, "required");
            }
        }
        RememberedLogin.apply(request, rememberMe);
        return authenticated;
    }

    private Authentication continueLogin(HttpServletRequest request, Authentication submitted, String method) {
        try {
            var factor = TwoStepVerification.Factor.valueOf(method);
            var pending = pending(request);
            var user = verification.finishLogin(pending, factor, request.getParameter("verificationCode"));
            var result = UsernamePasswordAuthenticationToken.authenticated(user, null, user.getAuthorities());
            result.setDetails(submitted.getDetails());
            result.eraseCredentials();
            clearPending(request);
            RememberedLogin.apply(request, pending.rememberMe());
            return result;
        } catch (IllegalArgumentException | SummerException failure) {
            throw challenge(request, "invalid");
        }
    }

    @Override
    public boolean redirectFailure(HttpServletRequest request, HttpServletResponse response,
                                   AuthenticationException failure) throws IOException {
        Object action = request.getAttribute(TWO_STEP_ACTION);
        if (!(failure instanceof InsufficientAuthenticationException) || !("required".equals(action) || "invalid".equals(action))) {
            loginLogs.record(request, request.getParameter("username"), LoginLog.Result.FAILURE);
            return false;
        }
        var pending = pending(request);
        if ("invalid".equals(action) && pending != null)
            loginLogs.record(request, pending.username(), LoginLog.Result.FAILURE);
        String method = request.getParameter("twoStepMethod");
        String selection = "EMAIL".equals(method) || "AUTHENTICATOR".equals(method) ? "&method=" + method : "";
        response.sendRedirect(request.getContextPath() + "/login?twoStep=" + action + selection);
        return true;
    }

    static TwoStepVerification.Pending pending(HttpServletRequest request) {
        var session = request.getSession(false);
        return session == null ? null : (TwoStepVerification.Pending) session.getAttribute(PENDING);
    }

    SecurityEmailVerification.Delivery sendEmail(HttpServletRequest request) {
        var pending = pending(request);
        var delivery = verification.sendLoginEmail(pending);
        var session = request.getSession(false);
        if (session != null && pending.equals(pending(request))) {
            session.setAttribute(EMAIL_DELIVERY, new EmailDelivery(true, false,
                    Instant.now().plusSeconds(delivery.retryAfterSeconds())));
        }
        return delivery;
    }

    static EmailDelivery emailDelivery(HttpServletRequest request) {
        var session = request.getSession(false);
        var delivery = session == null ? null : (EmailDelivery) session.getAttribute(EMAIL_DELIVERY);
        return delivery == null ? new EmailDelivery(false, false, Instant.EPOCH) : delivery;
    }

    static void clearPending(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session != null) {
            session.removeAttribute(PENDING);
            session.removeAttribute(EMAIL_DELIVERY);
        }
    }

    private static AuthenticationException challenge(HttpServletRequest request, String action) {
        request.setAttribute(TWO_STEP_ACTION, action);
        return new InsufficientAuthenticationException("Additional verification required");
    }
}
