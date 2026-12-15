package com.abluepoint.summer.security.web;

import com.abluepoint.summer.common.message.MessageResolver;
import com.abluepoint.summer.common.response.ResponseOutcome;
import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.response.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.web.access.AccessDeniedHandler;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

public final class JsonAccessDeniedHandler implements AccessDeniedHandler {

    private final ObjectMapper objectMapper;
    private final MessageResolver messages;

    public JsonAccessDeniedHandler(ObjectMapper objectMapper) {
        this(objectMapper, null);
    }

    public JsonAccessDeniedHandler(ObjectMapper objectMapper, MessageResolver messages) {
        this.objectMapper = objectMapper;
        this.messages = messages;
    }

    @Override
    public void handle(
            HttpServletRequest request,
            HttpServletResponse response,
            AccessDeniedException accessDeniedException
    ) throws IOException {
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        var code = CommonReturnCode.FORBIDDEN;
        var text = messages == null ? null : messages.resolve(code, new Object[0], request.getLocale());
        var envelope = ApiResponse.failure(code, text).withRequestId(SecurityRequestIds.from(request));
        request.setAttribute(ResponseOutcome.ATTRIBUTE, ResponseOutcome.of(envelope));
        objectMapper.writeValue(response.getOutputStream(), envelope);
    }
}
