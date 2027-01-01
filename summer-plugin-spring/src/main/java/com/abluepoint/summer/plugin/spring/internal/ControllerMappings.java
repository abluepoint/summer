package com.abluepoint.summer.plugin.spring.internal;

import org.springframework.core.MethodIntrospector;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.*;

/** Use Spring's own merged mappings both at build time and on the resolved bundle classes. */
public final class ControllerMappings extends RequestMappingHandlerMapping {
    public record Route(Class<?> owner, Method method, String id, String verb, String path, Arguments arguments) {
        public Map<String, Object> declaration() {
            var op = new LinkedHashMap<String, Object>();
            op.put("id", id);
            op.put("method", verb);
            op.put("path", path);
            if (arguments.body()) op.put("consumes", MediaType.APPLICATION_JSON_VALUE);
            op.put("fields", arguments.fields());
            return op;
        }

        String identity() {
            return owner.getName() + "#" + method.getName() + "(" +
                    String.join(",", Arrays.stream(method.getGenericParameterTypes())
                            .map(java.lang.reflect.Type::getTypeName).toList()) + "):" +
                    method.getGenericReturnType().getTypeName();
        }
    }

    public static boolean component(Class<?> type) {
        return !type.isInterface() && !Modifier.isAbstract(type.getModifiers()) &&
                AnnotatedElementUtils.hasAnnotation(type, Component.class);
    }

    public List<Route> routes(Collection<Class<?>> components) {
        return routes(components, false);
    }

    public List<Route> routes(Collection<Class<?>> components, boolean hasTasks) {
        var routes = new TreeMap<String, Route>();
        for (Class<?> type : components) {
            if (!AnnotatedElementUtils.hasAnnotation(type, RestController.class)) continue;
            var methods = MethodIntrospector.selectMethods(type,
                    (MethodIntrospector.MetadataLookup<RequestMappingInfo>) m -> getMappingForMethod(m, type));
            methods.forEach((method, mapping) -> {
                var route = route(type, method, mapping);
                if (routes.putIfAbsent(route.id(), route) != null)
                    throw new IllegalArgumentException("Duplicate plugin operation name: " + route.id());
            });
        }
        if (routes.isEmpty() && !hasTasks) throw new IllegalArgumentException("A plugin needs a mapped @RestController");
        return List.copyOf(routes.values());
    }

    private Route route(Class<?> owner, Method method, RequestMappingInfo info) {
        var paths = info.getPatternValues();
        var methods = info.getMethodsCondition().getMethods();
        if (!Modifier.isPublic(method.getModifiers()) || Modifier.isStatic(method.getModifiers())
                || paths.size() != 1 || methods.size() != 1 || !info.getHeadersCondition().isEmpty()
                || !info.getParamsCondition().isEmpty() || !info.getVersionCondition().isEmpty()
                || info.getCustomCondition() != null)
            throw new IllegalArgumentException("Expected a public plugin method with one path and verb: " + method);
        String path = paths.iterator().next();
        String verb = methods.iterator().next().name();
        var mapping = AnnotatedElementUtils.findMergedAnnotation(method, RequestMapping.class);
        String id = mapping == null || mapping.name().isEmpty() ? method.getName() : mapping.name();
        if (!id.matches("[a-zA-Z][a-zA-Z0-9_-]{0,79}") ||
                !Set.of("GET", "POST", "PUT", "PATCH", "DELETE").contains(verb)
                || path.length() > 1024 || !path.matches("(/([a-zA-Z0-9_-]+|\\{[a-zA-Z][a-zA-Z0-9_]*}))+"))
            throw new IllegalArgumentException("Unsupported plugin operation: " + method);
        var arguments = Arguments.of(method, path);
        if (arguments.body() && verb.equals("GET") || !info.getConsumesCondition().isEmpty() &&
                (!arguments.body() || !json(info.getConsumesCondition().getExpressions()))
                || !info.getProducesCondition().isEmpty() && !json(info.getProducesCondition().getExpressions()))
            throw new IllegalArgumentException("Only JSON request and response bodies are supported: " + method);
        return new Route(owner, method, id, verb, path, arguments);
    }

    private static boolean json(Set<? extends org.springframework.web.servlet.mvc.condition.MediaTypeExpression> expressions) {
        return expressions.size() == 1 && expressions.stream().allMatch(e ->
                !e.isNegated() && MediaType.APPLICATION_JSON.equals(e.getMediaType()));
    }
}
