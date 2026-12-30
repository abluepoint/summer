package com.abluepoint.summer.plugin.spring.internal;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.annotation.FieldList;
import com.abluepoint.summer.mvc.annotation.FieldSource;
import com.abluepoint.summer.mvc.validate.FieldValues;
import com.abluepoint.summer.plugin.spi.PluginAccess;
import com.abluepoint.summer.plugin.spi.PluginRequest;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.json.JsonMapper;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.*;

/** Bind Spring method arguments exclusively from Summer's validated, tenant-free input. */
public final class Arguments {
    private final List<Map<String, Object>> fields = new ArrayList<>();
    private final Map<String, FieldSource> sources = new HashMap<>();
    private final Parameter[] parameters;
    private final String[] names;
    private boolean body;

    private Arguments(Method method) {
        parameters = method.getParameters();
        names = new String[parameters.length];
    }

    public boolean body() { return body; }
    public List<Map<String, Object>> fields() { return List.copyOf(fields); }

    static Arguments of(Method method, String path) {
        var plan = new Arguments(method);
        var declared = new LinkedHashMap<String, Field>();
        if (!AnnotatedElementUtils.getMergedRepeatableAnnotations(method, FieldList.class).isEmpty())
            throw new IllegalArgumentException("Plugin operations require scalar @Field declarations");
        for (var field : AnnotatedElementUtils.getMergedRepeatableAnnotations(method, Field.class)) {
            if (declared.put(field.param(), field) != null || !field.name().isEmpty() && !field.name().equals(field.param()))
                throw new IllegalArgumentException("Duplicate or renamed plugin field " + field.param());
        }
        boolean allValues = false;
        for (int i = 0; i < plan.parameters.length; i++) {
            Parameter p = plan.parameters[i];
            for (var annotation : p.getAnnotations()) {
                var type = annotation.annotationType();
                if (type.getPackageName().equals(RequestParam.class.getPackageName()) && type != RequestParam.class
                        && type != PathVariable.class && type != RequestBody.class)
                    throw new IllegalArgumentException("Unsupported plugin parameter annotation: " + type.getName());
            }
            var variable = AnnotatedElementUtils.findMergedAnnotation(p, PathVariable.class);
            var query = AnnotatedElementUtils.findMergedAnnotation(p, RequestParam.class);
            var payload = p.getAnnotation(RequestBody.class);
            if (payload != null) {
                if (plan.body || query != null || variable != null || !payload.required())
                    throw new IllegalArgumentException("Ambiguous plugin request body");
                plan.body = true;
                continue;
            }
            if (p.getType() == PluginRequest.class || p.getType() == FieldValues.class) {
                allValues = true;
                continue;
            }
            if (p.getType() == PluginAccess.class) continue;
            if (query != null && (variable != null || !ValueConstants.DEFAULT_NONE.equals(query.defaultValue())))
                throw new IllegalArgumentException("Conflicting binding or default value: " + p);
            String name = variable != null ? variable.name() : query != null ? query.name() : "";
            if (name.isEmpty() && p.isNamePresent()) name = p.getName();
            Field field = declared.get(name);
            if (field == null) throw new IllegalArgumentException("Missing @Field or parameter name for " + p);
            boolean inPath = path.contains("{" + name + "}");
            if (variable != null && !inPath || query != null && inPath ||
                    query != null && query.required() != field.required() ||
                    (inPath || p.getType().isPrimitive()) && (!field.required() || field.nullable()))
                throw new IllegalArgumentException("Invalid path or optional parameter " + name);
            if (plan.sources.put(name, inPath ? FieldSource.PATH : FieldSource.PARAM) != null)
                throw new IllegalArgumentException("Repeated plugin parameter " + name);
            plan.names[i] = name;
        }
        for (var field : declared.values()) {
            String name = field.param();
            var source = plan.sources.get(name);
            if (source == null) {
                if (path.contains("{" + name + "}")) source = FieldSource.PATH;
                else if (plan.body) source = FieldSource.JSON;
                else if (allValues) source = FieldSource.PARAM;
                if (source == null || source == FieldSource.PATH && !allValues)
                    throw new IllegalArgumentException("Unbound plugin field " + name);
                plan.sources.put(name, source);
            }
            if (!List.of(field.sources()).contains(source))
                throw new IllegalArgumentException("Invalid source for " + name);
            var item = new LinkedHashMap<String, Object>();
            item.put("param", name);
            item.put("style", field.style());
            item.put("source", source.name());
            item.put("required", field.required());
            item.put("nullable", field.nullable());
            plan.fields.add(item);
        }
        for (String segment : path.split("/")) {
            if (segment.startsWith("{") && !declared.containsKey(segment.substring(1, segment.length() - 1)))
                throw new IllegalArgumentException("Missing @Field for path variable " + segment);
        }
        if (plan.body && declared.values().stream().noneMatch(f ->
                plan.sources.get(f.param()) == FieldSource.JSON && f.required()))
            throw new IllegalArgumentException("Missing required @Field for JSON body");
        return plan;
    }

    Object[] bind(PluginRequest request, PluginAccess access, JsonMapper mapper) {
        var args = new Object[parameters.length];
        for (int i = 0; i < parameters.length; i++) {
            Parameter p = parameters[i];
            if (p.getType() == PluginRequest.class) args[i] = request;
            else if (p.getType() == PluginAccess.class) args[i] = access;
            else if (p.getType() == FieldValues.class) args[i] = new FieldValues(new LinkedHashMap<>(request.fields()));
            else {
                Object value;
                if (names[i] == null) {
                    var json = new LinkedHashMap<String, Object>();
                    request.fields().forEach((key, v) -> {
                        if (sources.get(key) == FieldSource.JSON) json.put(key, v);
                    });
                    value = json;
                } else value = request.fields().get(names[i]);
                try {
                    args[i] = mapper.convertValue(value, mapper.constructType(p.getParameterizedType()));
                } catch (IllegalArgumentException | tools.jackson.core.JacksonException e) {
                    throw SummerException.withMessage(CommonReturnCode.INVALID_ARGUMENT,
                            "Invalid plugin parameter " + (names[i] == null ? "body" : names[i]), e);
                }
            }
        }
        return args;
    }
}
