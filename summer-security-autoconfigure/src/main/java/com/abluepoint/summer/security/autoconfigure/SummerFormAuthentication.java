package com.abluepoint.summer.security.autoconfigure;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;

/** Extension point before form login establishes a servlet security context. */
public interface SummerFormAuthentication {
    Authentication authenticate(HttpServletRequest request, AuthenticationManager passwords, Authentication submitted);

    default boolean redirectFailure(HttpServletRequest request, HttpServletResponse response,
                                    AuthenticationException failure) throws IOException {
        return false;
    }
}
