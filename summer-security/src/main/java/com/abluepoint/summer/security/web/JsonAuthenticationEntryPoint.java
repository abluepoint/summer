package com.abluepoint.summer.security.web;

import com.abluepoint.summer.common.message.MessageResolver;
import com.abluepoint.summer.common.response.ResponseOutcome;
import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.response.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

public final class JsonAuthenticationEntryPoint implements AuthenticationEntryPoint {

    private final ObjectMapper objectMapper;
    private final MessageResolver messages;

    public JsonAuthenticationEntryPoint(ObjectMapper objectMapper) {
        this(objectMapper, null);
    }

    public JsonAuthenticationEntryPoint(ObjectMapper objectMapper, MessageResolver messages) {
        this.objectMapper = objectMapper;
        this.messages = messages;
    }

    @Override
    public void commence(
            HttpServletRequest request,
            HttpServletResponse response,
            AuthenticationException authenticationException
    ) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        var code = CommonReturnCode.UNAUTHORIZED;
        var text = messages == null ? null : messages.resolve(code, new Object[0], request.getLocale());
        var envelope = ApiResponse.failure(code, text).withRequestId(SecurityRequestIds.from(request));
        request.setAttribute(ResponseOutcome.ATTRIBUTE, ResponseOutcome.of(envelope));
        objectMapper.writeValue(response.getOutputStream(), envelope);
    }
}
