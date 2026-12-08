package com.abluepoint.summer.sample.resource;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

class RuntimeCheckInBindingGuardTest {
    @Test
    void permitsOnlyTheInstalledRuntimeProtocolDespiteHistoricalBinding() throws Exception {
        String path = "/api/v1/public/runtime-connections/{runtimeId}/check-in";
        var history = mock(InterfaceResourceHistory.class);
        var guard = new InterfaceResourceBindingGuard(history);
        var request = new MockHttpServletRequest("POST", "/api/v1/public/runtime-connections/test/check-in");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, path);
        var response = new MockHttpServletResponse();
        Class<?> runtime = Class.forName("com.abluepoint.summer.sample.runtimeconnection.RuntimeCheckInController");

        HandlerMethod checkIn = mock(HandlerMethod.class);
        doReturn(runtime).when(checkIn).getBeanType();
        when(checkIn.getMethod()).thenReturn(runtime.getDeclaredMethod("checkIn", String.class, String.class,
                String.class, java.util.UUID.class, jakarta.servlet.http.HttpServletRequest.class));
        when(history.isReplaced(eq("POST"), eq(path), anyString())).thenReturn(true);

        assertTrue(guard.preHandle(request, response, checkIn));

        HandlerMethod replacement = mock(HandlerMethod.class);
        doReturn(Replacement.class).when(replacement).getBeanType();
        when(replacement.getMethod()).thenReturn(Replacement.class.getDeclaredMethod("checkIn"));
        assertThrows(AccessDeniedException.class, () -> guard.preHandle(request, response, replacement));
    }

    static class Replacement {
        void checkIn() {}
    }
}
