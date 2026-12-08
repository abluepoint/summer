package com.abluepoint.summer.sample.development;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

record CodexPredictionConfig(String prompt, String effort, Set<String> unsupportedModels) {
    @FunctionalInterface
    interface Source {
        Optional<CodexPredictionConfig> read(CodexQueries rpc) throws IOException, InterruptedException;
    }

    private static final URI ENDPOINT = URI.create("https://chatgpt.com/backend-api/wham/predictions/config");
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();
    private static final JsonMapper JSON = JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    // ECMAScript trim() also treats no-break spaces and the byte-order mark as whitespace.
    private static final Pattern TRIM = Pattern.compile("^[\\s\\p{Zs}\\x{2028}\\x{2029}\\x{FEFF}]+|[\\s\\p{Zs}\\x{2028}\\x{2029}\\x{FEFF}]+\\z");
    // The desktop formatter serializes its nullable suggestion schema without $schema.
    private static final String SCHEMA_SUFFIX = "\n\nReturn only JSON matching this schema: "
            + "{\"type\":\"object\",\"properties\":{\"suggestion\":{\"type\":[\"string\",\"null\"]}},"
            + "\"required\":[\"suggestion\"],\"additionalProperties\":false}.";

    static Optional<CodexPredictionConfig> read(CodexQueries rpc) throws IOException, InterruptedException {
        return read(rpc, HTTP);
    }

    static Optional<CodexPredictionConfig> read(CodexQueries rpc, HttpClient http) throws IOException, InterruptedException {
        var account = rpc.call("account/read", Map.of()).path("account");
        if (!"chatgpt".equals(account.path("type").asString(""))) return Optional.empty();
        var auth = rpc.call("getAuthStatus", Map.of("includeToken", true, "refreshToken", false));
        String token = auth.path("authToken").asString("");
        if (!"chatgpt".equals(auth.path("authMethod").asString("")) || token.isBlank()) return Optional.empty();
        var request = HttpRequest.newBuilder(ENDPOINT).timeout(Duration.ofSeconds(10))
                .header("Accept", "application/json").header("Authorization", "Bearer " + token).GET().build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() != 200) throw new IOException("Codex prediction configuration unavailable");
        try {
            return parse(JSON.readTree(response.body()));
        } catch (JacksonException invalid) {
            throw new IOException("Invalid Codex prediction configuration");
        }
    }

    static Optional<CodexPredictionConfig> parse(JsonNode config) {
        if (!config.path("is_enabled").isBoolean() || !config.path("is_enabled").asBoolean()
                || !config.path("prompt").isString()) return Optional.empty();
        var complete = config.path("prompt_with_schema");
        String prompt = complete.isString() && !TRIM.matcher(complete.asString()).replaceAll("").isEmpty()
                ? complete.asString() : config.path("prompt").asString() + SCHEMA_SUFFIX;
        var unsupported = new HashSet<String>();
        config.path("unsupported_models").forEach(model -> unsupported.add(model.asString("")));
        return Optional.of(new CodexPredictionConfig(prompt, config.path("prediction_reasoning_effort").asString(""),
                Set.copyOf(unsupported)));
    }

    static Optional<String> suggestion(String response) {
        if (response.isBlank()) return Optional.empty();
        try {
            var value = JSON.readTree(response).path("suggestion");
            if (!value.isString()) return Optional.empty();
            String text = TRIM.matcher(value.asString()).replaceAll("");
            if (!text.isEmpty() && text.length() <= 8000) return Optional.of(text);
        } catch (JacksonException invalid) {
            // The client ignores samples that do not contain a structured suggestion.
        }
        return Optional.empty();
    }
}
