package com.abluepoint.summer.sample.authorization;

import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.method.HandlerMethod;

/** The signed client identity is restricted to the service interface declared for this grant. */
public final class ApplicationConnectionAccess {
    public static final String TYPE_SETTING = "summer.application-connection-type";
    public static final String SERVICE_CLIENT_CLAIM = "summer_application_client";
    public static final String LOGIN = "USER_LOGIN";
    public static final String SERVICE = "SERVICE";
    public static final String PROXY = "PROXY";
    public static final String MANAGED = "MANAGED";
    public static final String SERVICE_SCOPE = "enterprise.application-profile.read";
    public static final String SERVICE_PATH = "/api/v1/enterprises/{enterpriseId}/application-profile";

    private ApplicationConnectionAccess() {}

    public static String serviceClient(Authentication actor) {
        return actor instanceof JwtAuthenticationToken jwt
                ? jwt.getToken().getClaimAsString(SERVICE_CLIENT_CLAIM) : null;
    }

    public static boolean serviceHandler(Object handler, String method) {
        return "GET".equals(method) && handler instanceof HandlerMethod action
                && action.getBeanType().equals(OAuthClientManagementController.class)
                && action.getMethod().getName().equals("applicationProfile");
    }
}
