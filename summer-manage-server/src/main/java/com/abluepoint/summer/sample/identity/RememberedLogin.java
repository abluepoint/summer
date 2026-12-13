package com.abluepoint.summer.sample.identity;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

/** A fixed deadline, established only after all required factors have succeeded. */
final class RememberedLogin {
    static final int SECONDS = Math.toIntExact(Duration.ofDays(7).toSeconds());
    static final String UNTIL = "summer_remember_until";
    private static final String DEADLINE = RememberedLogin.class.getName() + ".deadline";
    private static final String ORIGINAL_TIMEOUT = RememberedLogin.class.getName() + ".originalTimeout";

    private RememberedLogin() {}

    static void apply(HttpServletRequest request, boolean rememberMe) {
        var session = request.getSession();
        // Session fixation protection rotates the ID but retains attributes and timeout.
        if (session.getAttribute(ORIGINAL_TIMEOUT) instanceof Integer original) {
            session.setMaxInactiveInterval(original);
            session.removeAttribute(ORIGINAL_TIMEOUT);
        }
        if (rememberMe) {
            session.setAttribute(ORIGINAL_TIMEOUT, session.getMaxInactiveInterval());
            session.setMaxInactiveInterval(SECONDS);
            request.setAttribute(DEADLINE, Instant.now().truncatedTo(ChronoUnit.MILLIS).plusSeconds(SECONDS));
        }
    }

    static Instant deadline(HttpServletRequest request) {
        return (Instant) request.getAttribute(DEADLINE);
    }
}
