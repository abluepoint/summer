package com.abluepoint.summer.plugin.spi;

import java.util.Map;
import java.util.Objects;

public record PluginRequest(String requestId, Map<String, ?> fields) {
    public PluginRequest {
        Objects.requireNonNull(requestId);
        fields = PluginResult.copy(fields);
    }
}
