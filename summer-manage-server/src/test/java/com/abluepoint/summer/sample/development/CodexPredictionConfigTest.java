package com.abluepoint.summer.sample.development;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class CodexPredictionConfigTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void matchesTheDesktopFormatterForBothConfigForms() {
        String base = "  基础指令\r\n";
        String complete = "  原样返回\r\n";
        var config = JSON.createObjectNode().put("is_enabled", true).put("prompt", base)
                .put("prediction_reasoning_effort", "high").put("prompt_with_schema", complete);
        assertThat(CodexPredictionConfig.parse(config).orElseThrow().prompt()).isEqualTo(complete);
        config.put("prompt_with_schema", " \t\u00a0\ufeff ");
        var settings = CodexPredictionConfig.parse(config).orElseThrow();
        assertThat(settings.effort()).isEqualTo("high");
        assertThat(settings.prompt()).isEqualTo(base + "\n\nReturn only JSON matching this schema: "
                + "{\"type\":\"object\",\"properties\":{\"suggestion\":{\"type\":[\"string\",\"null\"]}},"
                + "\"required\":[\"suggestion\"],\"additionalProperties\":false}.");
        assertThat(CodexPredictionConfig.parse(config.put("is_enabled", false))).isEmpty();
    }

    @Test
    void extractsOnlyTheStructuredSuggestion() {
        assertThat(CodexPredictionConfig.suggestion("{\"suggestion\":\"  继续  \",\"confidence_score\":0.8}")).contains("继续");
        for (String text : new String[]{"", "null", "unstructured", "{}", "{\"suggestion\":null}", "{\"suggestion\":123}",
                "{\"suggestion\":\"text\"} {}"})
            assertThat(CodexPredictionConfig.suggestion(text)).isEmpty();
    }

    @Test
    void requestsOnlyThePredictionConfigThroughTheActiveChatGptLogin() throws Exception {
        var rpc = mock(CodexQueries.class);
        var http = mock(HttpClient.class);
        when(rpc.call("account/read", Map.of())).thenReturn(JSON.readTree("{\"account\":{\"type\":\"apiKey\"}}"),
                JSON.readTree("{\"account\":{\"type\":\"chatgpt\"}}"));
        assertThat(CodexPredictionConfig.read(rpc, http)).isEmpty();
        verifyNoInteractions(http);
        when(rpc.call("getAuthStatus", Map.of("includeToken", true, "refreshToken", false)))
                .thenReturn(JSON.readTree("{\"authMethod\":\"chatgpt\",\"authToken\":\"fixture\"}"));
        @SuppressWarnings("unchecked") HttpResponse<byte[]> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.body()).thenReturn("{\"is_enabled\":true,\"prompt\":\"base\",\"prompt_with_schema\":\"exact\"}"
                .getBytes(StandardCharsets.UTF_8));
        when(http.send(any(), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<byte[]>>any())).thenReturn(response);
        assertThat(CodexPredictionConfig.read(rpc, http).orElseThrow().prompt()).isEqualTo("exact");
        var request = ArgumentCaptor.forClass(HttpRequest.class);
        verify(http).send(request.capture(), any());
        assertThat(request.getValue().uri().toString()).isEqualTo("https://chatgpt.com/backend-api/wham/predictions/config");
        assertThat(request.getValue().headers().firstValue("Authorization")).contains("Bearer fixture");
        assertThat(request.getValue().bodyPublisher()).isEmpty();
    }
}
