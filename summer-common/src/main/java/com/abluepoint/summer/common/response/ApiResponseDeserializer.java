package com.abluepoint.summer.common.response;

import com.abluepoint.summer.common.error.ReturnCode;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.BeanProperty;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.ValueDeserializer;

import java.time.Instant;

/** Decode the discriminator before converting data. A failure never binds to the success DTO. */
final class ApiResponseDeserializer extends ValueDeserializer<ApiResponse<?>> {
    private final JavaType dataType;

    ApiResponseDeserializer() {
        this(null);
    }

    private ApiResponseDeserializer(JavaType dataType) {
        this.dataType = dataType;
    }

    @Override
    public ValueDeserializer<?> createContextual(DeserializationContext context, BeanProperty property) {
        var type = context.getContextualType();
        return new ApiResponseDeserializer(type == null
                ? context.constructType(Object.class) : type.containedTypeOrUnknown(0));
    }

    @Override
    public ApiResponse<?> deserialize(JsonParser parser, DeserializationContext context) {
        var root = context.readTree(parser);
        var code = root.path("code");
        if (!code.isIntegralNumber() || !code.canConvertToInt() || !root.has("data")) {
            return context.reportInputMismatch(ApiResponse.class, "Expected integer code and data");
        }
        String id = root.path("requestId").asString(null);
        Instant time = root.hasNonNull("timestamp") ? context.readTreeAsValue(root.get("timestamp"), Instant.class) : null;
        var data = root.get("data");
        if (code.intValue() == ReturnCode.SUCCESS) {
            Object value = data.isNull() ? null : context.readTreeAsValue(data, dataType);
            return new ApiResponse<>(true, value, null, id, time);
        }
        if (!data.path("error").isObject() || code.intValue() <= ReturnCode.SUCCESS || code.intValue() > 49999) {
            return context.reportInputMismatch(ApiResponse.class, "Expected a failure code and data.error");
        }
        var details = context.readTreeAsValue(data.get("error"), ApiResponse.ErrorDetails.class);
        var error = new ApiError(code.intValue(), details.message(), details.violations(), null, details.recoveryAction());
        return new ApiResponse<>(false, null, error, id, time);
    }
}
