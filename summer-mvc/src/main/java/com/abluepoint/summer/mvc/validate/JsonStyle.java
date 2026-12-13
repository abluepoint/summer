package com.abluepoint.summer.mvc.validate;

import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;
import tools.jackson.databind.JsonNode;

/** Validate a structured JSON value directly, without converting it to a string or parsing it twice. */
public final class JsonStyle extends AbstractStyle {
    private final Predicate<JsonNode> predicate;

    public JsonStyle(String description, Predicate<JsonNode> predicate) {
        super(JsonNode.class, description, Map.of());
        this.predicate = Objects.requireNonNull(predicate);
    }

    public boolean accepts(JsonNode value) {
        return predicate.test(value);
    }

    @Override
    public boolean validate(String value) {
        return false;
    }

    @Override
    public Object getTypedObject(String value) {
        throw new IllegalArgumentException("Expected a JSON value");
    }
}
