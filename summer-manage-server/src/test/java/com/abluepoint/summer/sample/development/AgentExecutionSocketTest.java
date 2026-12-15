package com.abluepoint.summer.sample.development;

import com.abluepoint.summer.mvc.validate.Styles;
import com.abluepoint.summer.sample.identity.AgentTaskNotifications;
import com.abluepoint.summer.sample.identity.SessionStreamAccess;
import com.abluepoint.summer.sample.resource.BusinessResourceAccess;
import org.junit.jupiter.api.Test;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.web.socket.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static com.abluepoint.summer.sample.development.AgentRuntime.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentExecutionSocketTest {
    private final JsonMapper json = JsonMapper.builder().findAndAddModules().build();
    private final BlockingQueue<JsonNode> frames = new LinkedBlockingQueue<>();

    private JsonNode next(String method) throws Exception {
        for (int i = 0; i < 10; i++) {
            var frame = frames.poll(3, TimeUnit.SECONDS);
            assertThat(frame).as(method).isNotNull();
            if (frame.path("method").asString("").equals(method)) return frame.path("params");
        }
        throw new AssertionError(method);
    }

    @Test void streamsOwnedRevisionsAndStopsAfterRevocation() throws Exception {
        var runtime = mock(AgentRuntime.class);
        var execution = new AgentExecutionSessions("tenant", Path.of("/project"), runtime, true);
        var sink = new AtomicReference<Consumer<RunEvent>>();
        var done = new CompletableFuture<RunResult>();
        when(runtime.execute(any(), any())).thenAnswer(call -> {
            sink.set(call.getArgument(1));
            return done;
        });
        var sessions = mock(SessionStreamAccess.class);
        var active = new java.util.concurrent.atomic.AtomicBoolean(true);
        when(sessions.capture(any(), any())).thenReturn(active::get);
        var access = mock(BusinessResourceAccess.class);
        when(access.requireHttp(any(), any(), anyString(), anyString(), eq("enterprise.agent-execution.run"))).thenReturn(true);
        var notifications = mock(AgentTaskNotifications.class);
        var delivered = mock(AgentTaskNotifications.Delivery.class);
        when(notifications.onSuccess(any())).thenReturn(delivered);
        var handler = new AgentExecutionSocket(new AgentExecutionProfiles(null, execution, null),
                mock(ExecutionProjects.class), sessions, access, json,
                Map.of("agentPromptStyle", Styles.string().nonBlank().maxLength(8000).build()), notifications);
        var request = new MockHttpServletRequest();
        request.getSession();
        request.addHeader("Origin", "http://localhost");
        request.setParameter("enterpriseId", "tenant");
        request.setUserPrincipal(new TestingAuthenticationToken("alice", "unused", "USER"));
        var socket = mock(WebSocketSession.class);
        var attributes = new HashMap<String, Object>();
        when(socket.getAttributes()).thenReturn(attributes);
        when(socket.isOpen()).thenReturn(true);
        doAnswer(call -> {
            frames.add(json.readTree(((TextMessage) call.getArgument(0)).getPayload()));
            return null;
        }).when(socket).sendMessage(any());
        assertThat(handler.beforeHandshake(new ServletServerHttpRequest(request), null, handler, attributes)).isTrue();
        handler.afterConnectionEstablished(socket);
        try {
            UUID id = UUID.randomUUID();
            var params = Map.of("threadId", id, "turnId", id, "prompt", "检查", "token", 8, "revision", 0);
            var start = new TextMessage(json.writeValueAsString(Map.of("method", "turn/start", "id", 1, "params", params)));
            handler.handleTextMessage(socket, start);
            handler.handleTextMessage(socket, start);
            verify(runtime, times(1)).execute(any(), any());
            sink.get().accept(new RunEvent(1, Instant.now(), new TextDelta("message", "第一段")));
            handler.handleTextMessage(socket, new TextMessage(json.writeValueAsString(
                    Map.of("method", "summer/session/sync", "id", 2, "params", params))));
            assertThat(next("summer/turn/updated").path("turn").path("text").asString()).isEqualTo("第一段");
            sink.get().accept(new RunEvent(2, Instant.now(), new TextDelta("message", "第二段")));
            assertThat(next("item/agentMessage/delta").path("delta").asString()).isEqualTo("第二段");
            done.complete(new RunResult(RunStatus.SUCCEEDED, Optional.of("完成"), Optional.empty()));
            assertThat(next("turn/completed").path("turn").path("text").asString()).isEqualTo("完成");
            verify(delivered, timeout(2000).times(1)).send(
                    eq(new AgentTaskNotifications.Target("tenant", id, null)), eq("检查"), eq("完成"), anyLong());
            verify(notifications, atLeastOnce()).onSuccess((org.springframework.security.core.Authentication) request.getUserPrincipal());
            active.set(false);
            handler.handleTextMessage(socket, start);
            verify(socket).close(CloseStatus.POLICY_VIOLATION);
        } finally {
            handler.afterConnectionClosed(socket, CloseStatus.NORMAL);
        }
        assertThat(execution.listeners).isEmpty();
    }
}
