package com.abluepoint.summer.mvc.support;

import com.abluepoint.summer.common.response.ApiResponse;
import com.abluepoint.summer.mvc.error.DefaultErrorStatusResolver;
import com.abluepoint.summer.mvc.request.RequestIdAccessor;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

class ResponseBoundaryTest {
    private final ObjectMapper json = new ObjectMapper();
    private final RequestIdAccessor ids = () -> "response-test";
    private final ApiResponseResolver resolver = new ApiResponseResolver(
            (code, args, locale) -> code.defaultMessage(), new DefaultErrorStatusResolver(), ids);
    private final org.springframework.test.web.servlet.MockMvc http = MockMvcBuilders.standaloneSetup(new Endpoint())
            .setControllerAdvice(new ApiExceptionHandler(resolver, ids), new SummerResponseBodyAdvice(json, ids, resolver, true))
            .build();

    @Test void rejectsContradictorySuccess() throws Exception {
        failure("/missing", 404, 30000);
        failure("/conflict", 409, 30001);
        failure("/rejected", 404, 30000);
        failure("/raw-invalid", 409, 30001);
    }

    @Test void skipsNoBodyStatuses() throws Exception {
        for (int status : new int[]{204, 304}) {
            var response = http.perform(get("/" + status)).andReturn().getResponse();
            assertThat(response.getStatus()).isEqualTo(status);
            assertThat(response.getContentAsByteArray()).isEmpty();
        }
    }

    @Test void invalidAndMissingQueryAreFieldFailures() throws Exception {
        for (String path : new String[]{"/query?id=text", "/query"}) {
            var body = failure(path, 400, 10003);
            assertThat(body.at("/data/error/violations/0/field").asString()).isEqualTo("id");
        }
    }

    @Test void nativeMethodAndMediaFailuresKeepTheirResponseHeaders() throws Exception {
        var method = http.perform(post("/query")).andReturn().getResponse();
        assertThat(method.getStatus()).isEqualTo(405);
        assertThat(method.getHeader("Allow")).contains("GET");
        assertThat(json.readTree(method.getContentAsByteArray()).path("code").asInt()).isEqualTo(10002);
        var media = http.perform(post("/json").contentType("text/plain").content("secret")).andReturn().getResponse();
        assertThat(media.getStatus()).isEqualTo(415);
        assertThat(media.getHeader("Accept")).contains("application/json");
        assertThat(json.readTree(media.getContentAsByteArray()).path("code").asInt()).isEqualTo(10004);
        assertThat(media.getContentAsString()).doesNotContain("secret");
    }

    @Test void futureActionDoesNotHideFailure() {
        var body = json.readValue("""
                {"code":31503,"data":{"error":{"message":"changed","recoveryAction":"FUTURE","violations":[]}}}
                """, ApiResponse.class);
        assertThat(body.code()).isEqualTo(31503);
        assertThat(body.error().recoveryAction().name()).isEqualTo("NONE");
    }

    private tools.jackson.databind.JsonNode failure(String url, int status, int code) throws Exception {
        var exchange = http.perform(get(url)).andReturn();
        var response = exchange.getResponse();
        assertThat(exchange.getRequest().getAttribute(com.abluepoint.summer.common.response.ResponseOutcome.ATTRIBUTE))
                .isInstanceOfSatisfying(com.abluepoint.summer.common.response.ResponseOutcome.class, outcome -> {
                    assertThat(outcome.returnCode()).isEqualTo(code);
                    assertThat(outcome.messageKey()).startsWith("SUMMER_");
                });
        assertThat(response.getStatus()).isEqualTo(status);
        var body = json.readTree(response.getContentAsByteArray());
        assertThat(body.path("code").asInt()).isEqualTo(code);
        assertThat(body.at("/data/error").isObject()).isTrue();
        assertThat(body.toString()).doesNotContain("secret", "messageKey");
        return body;
    }

    @RestController
    static class Endpoint {
        @GetMapping("/raw-invalid") @com.abluepoint.summer.mvc.api.RawResponse
        ApiResponse<Void> rawInvalid() {
            return ApiResponse.failure(com.abluepoint.summer.common.error.CommonReturnCode.CONFLICT);
        }
        @GetMapping("/rejected") void rejected() {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND, "secret");
        }
        @GetMapping("/missing") ResponseEntity<Map<String, String>> missing() {
            return ResponseEntity.status(404).body(Map.of("diagnostic", "secret"));
        }
        @GetMapping("/conflict") ResponseEntity<ApiResponse<Void>> conflict() {
            return ResponseEntity.status(409).body(ApiResponse.ok());
        }
        @GetMapping("/204") ResponseEntity<Void> empty() { return ResponseEntity.noContent().build(); }
        @GetMapping("/304") ResponseEntity<Void> unchanged() { return ResponseEntity.status(304).build(); }
        @org.springframework.web.bind.annotation.PostMapping(value = "/json", consumes = "application/json")
        void json() {}
        @GetMapping("/query") int query(@RequestParam("id") int id) { return id; }
    }
}
