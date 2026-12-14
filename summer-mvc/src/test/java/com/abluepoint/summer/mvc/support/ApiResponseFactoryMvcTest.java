package com.abluepoint.summer.mvc.support;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.common.response.ApiError;
import com.abluepoint.summer.common.response.ApiResponse;
import com.abluepoint.summer.mvc.api.RawResponse;
import com.abluepoint.summer.mvc.error.DefaultErrorStatusResolver;
import com.abluepoint.summer.mvc.request.RequestIdAccessor;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

class ApiResponseFactoryMvcTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final RequestIdAccessor ids = () -> "response-test";
    private final ApiResponseResolver resolver = new ApiResponseResolver(
            (code, args, locale) -> "translated " + args[0],
            new DefaultErrorStatusResolver(Map.of(CommonReturnCode.CONFLICT, HttpStatus.PRECONDITION_FAILED)), ids);

    private MockMvc mvc(boolean wrap) {
        return MockMvcBuilders.standaloneSetup(new Endpoint())
                .setControllerAdvice(new ApiExceptionHandler(resolver, ids),
                        new SummerResponseBodyAdvice(mapper, ids, resolver, wrap)).build();
    }

    @Test
    void explicitResultsKeepTheirMappingEvenWhenImplicitWrappingIsDisabled() throws Exception {
        for (boolean wrap : List.of(true, false)) {
            MockMvc http = mvc(wrap);
            var ordinary = http.perform(get("/ordinary")).andReturn().getResponse();
            assertThat(mapper.readTree(ordinary.getContentAsString()).has("code")).isEqualTo(wrap);
            for (String path : List.of("/returned", "/thrown", "/entity")) {
                var response = http.perform(get(path)).andReturn().getResponse();
                assertThat(response.getStatus()).isEqualTo(412);
                assertThat(response.getHeaders("X-Request-Id")).containsExactly("response-test");
                var body = mapper.readTree(response.getContentAsString());
                assertThat(body.propertyNames()).containsExactlyInAnyOrder("code", "data", "requestId", "timestamp");
                assertThat(body.path("data").propertyNames()).containsExactly("error");
                assertThat(body.path("data").path("error").propertyNames())
                        .containsExactlyInAnyOrder("message", "recoveryAction", "violations");
                assertThat(body.has("success")).isFalse();
                assertThat(body.path("data").path("error").isObject()).isTrue();
                assertThat(body.path("requestId").asString()).isEqualTo("response-test");
                assertThat(body.path("data").path("error").size()).isEqualTo(3);
                assertThat(body.path("code").intValue()).isEqualTo(30001);
                assertThat(body.path("data").path("error").path("message").asString()).isEqualTo("translated conflict");
                if (path.equals("/entity")) assertThat(response.getHeader("X-Extra")).isEqualTo("kept");
            }
        }
    }

    @Test
    void internalMetadataIsAbsentEvenWhenAnAdapterWritesJsonDirectly() {
        var result = ApiResponse.failureWithArguments(CommonReturnCode.CONFLICT, "private-argument");
        var json = mapper.writeValueAsString(result);
        assertThat(json).doesNotContain("source", "returnCode", "private-argument", "SUMMER_CONFLICT");
        assertThat(mapper.readTree(json).path("data").path("error").size()).isEqualTo(3);
        var decoded = mapper.readValue(json, ApiResponse.class);
        assertThat(decoded.error().code()).isEqualTo(30001);
        assertThat(decoded.error().source()).isNull();
    }

    record Payload(String error) {}

    @Test
    void decodesTypedSuccessAndFailureByCodeEvenWhenBusinessDataContainsError() {
        var type = new tools.jackson.core.type.TypeReference<ApiResponse<Payload>>() {};
        var value = ApiResponse.success(new Payload("business field"), "id");
        var json = mapper.writeValueAsString(value);
        assertThat(mapper.readTree(json).propertyNames()).containsExactlyInAnyOrder("code", "data", "requestId", "timestamp");
        assertThat(mapper.readTree(json).path("code").intValue()).isEqualTo(10000);
        assertThat(mapper.readValue(json, type).data()).isEqualTo(value.data());
        var empty = mapper.readTree(mapper.writeValueAsString(ApiResponse.ok()));
        assertThat(empty.get("data").isNull()).isTrue();
        assertThat(empty.path("code").intValue()).isEqualTo(10000);
        var failure = ApiResponse.failure(CommonReturnCode.INVALID_ARGUMENT, "Invalid",
                List.of(new ApiError.FieldViolation("name", "required")));
        var decoded = mapper.readValue(mapper.writeValueAsString(failure), type);
        assertThat(decoded.success()).isFalse();
        assertThat(decoded.code()).isEqualTo(10003);
        assertThat(decoded.error().violations()).isEqualTo(failure.error().violations());
        assertThat(decoded.error().recoveryAction().name()).isEqualTo("CORRECT_INPUT");
    }

    @Test
    void preservesResolvedFailureStatusAndHeadersAndIgnoresRawResponses() throws Exception {
        MockMvc http = mvc(true);
        var legacy = http.perform(get("/legacy")).andReturn().getResponse();
        assertThat(legacy.getStatus()).isEqualTo(429);
        assertThat(legacy.getHeader("Retry-After")).isEqualTo("5");
        assertThat(mapper.readTree(legacy.getContentAsString()).path("requestId").asString()).isEqualTo("previous");
        var missingStatus = http.perform(get("/legacy-unclassified")).andReturn().getResponse();
        assertThat(missingStatus.getStatus()).isEqualTo(500);
        assertThat(mapper.readTree(missingStatus.getContentAsString()).path("requestId").asString()).isEqualTo("current");
        var raw = http.perform(get("/raw")).andReturn().getResponse();
        assertThat(raw.getStatus()).isEqualTo(409);
        assertThat(mapper.readTree(raw.getContentAsString()).path("data").path("error").has("source")).isFalse();
    }

    @RestController
    static class Endpoint {
        @GetMapping("/ordinary")
        Map<String, Boolean> ordinary() { return Map.of("present", true); }

        @GetMapping("/returned")
        ApiResponse<Void> returned() {
            return ApiResponse.failureWithArguments(CommonReturnCode.CONFLICT, "conflict");
        }

        @GetMapping("/entity")
        ResponseEntity<ApiResponse<Void>> entity() {
            return ResponseEntity.ok().header("X-Extra", "kept").body(returned());
        }

        @GetMapping("/thrown")
        ApiResponse<Void> thrown() { throw new SummerException(CommonReturnCode.CONFLICT, "conflict"); }

        @GetMapping("/legacy")
        ResponseEntity<ApiResponse<Void>> legacy() {
            var error = new ApiError(30110, "limited", List.of());
            return ResponseEntity.status(429).header("Retry-After", "5").body(ApiResponse.failure(error, "previous"));
        }

        @GetMapping("/legacy-unclassified")
        ResponseEntity<ApiResponse<Void>> unclassified() {
            var error = new ApiError(40000, "internal", List.of());
            return ResponseEntity.ok().header("X-Request-Id", "current").body(ApiResponse.failure(error, "old"));
        }

        @GetMapping("/raw") @RawResponse
        ResponseEntity<ApiResponse<Void>> raw() {
            return ResponseEntity.status(409).body(ApiResponse.failure(CommonReturnCode.CONFLICT, "raw"));
        }
    }
}
