package com.abluepoint.summer.sample.systemparameter;

import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import java.util.Optional;

/** Narrow plugin-facing entry point for active parameters within current interface and data permissions. */
@Service
public class PublishedParameterReader {
    public record Value(Object value, long version) {}
    private final SystemParameterService parameters;
    PublishedParameterReader(SystemParameterService parameters) { this.parameters = parameters; }
    public Optional<Value> read(String key, Authentication auth) {
        return read(key, auth, null);
    }
    public Optional<Value> readInteger(String key, Authentication auth) {
        return read(key, auth, SystemParameterType.INTEGER);
    }
    private Optional<Value> read(String key, Authentication auth, SystemParameterType type) {
        try {
            return Optional.of(parameters.publishedRead(key, auth, type));
        } catch (com.abluepoint.summer.common.error.SummerException failure) {
            if (failure.returnCode().category() == com.abluepoint.summer.common.error.ErrorCategory.NOT_FOUND) return Optional.empty();
            throw failure;
        }
    }
}
