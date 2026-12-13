package com.abluepoint.summer.sample.operationlog;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.persistence.JpaQueries;
import com.abluepoint.summer.sample.resource.InterfaceResourceDescriptor;
import com.abluepoint.summer.sample.resource.LogActionDirectory;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.stereotype.Service;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

@Service
public class InterfaceLogActions implements LogActionDirectory {
    private static final Pattern IDENTIFIER = Pattern.compile("[a-zA-Z_][a-zA-Z_0-9]{0,63}");
    private final JpaQueries db;
    private final ObjectProvider<RequestMappingHandlerMapping> mappings;

    InterfaceLogActions(JpaQueries db, ObjectProvider<RequestMappingHandlerMapping> mappings) {
        this.db = db;
        this.mappings = mappings;
    }

    record Declaration(String table, String field) {}

    static Declaration declaration(HandlerMethod method) {
        Logable log = method.getMethodAnnotation(Logable.class);
        if (log == null) log = AnnotatedElementUtils.findMergedAnnotation(method.getBeanType(), Logable.class);
        if (log == null) return null;
        if (log.table().isEmpty() && log.field().isEmpty()) return new Declaration(null, null);
        if (!IDENTIFIER.matcher(log.table()).matches() || !IDENTIFIER.matcher(log.field()).matches())
            throw new IllegalStateException("@Logable requires both table and field or neither on " + method.getMethod());
        return new Declaration(log.table(), log.field());
    }

    private static final String ACTIVE = """
            from summer_interface_resource
            where active=true and application_id='application' and source='MVC'
            """;

    String resolve(String id, String method, String path) {
        if (id != null) {
            var values = db.queryForList("select log_action " + ACTIVE
                    + " and resource_id=? and http_method=? and normalized_path=? and log_action is not null",
                    String.class, id, method, path);
            if (values.size() == 1) return values.getFirst();
        }
        return OperationLog.bounded(method + " " + path, 80);
    }

    private record Target(String handler, Declaration log) {}
    private record Route(String method, String path, String provenance) {}
    private record Binding(String method, String path, String handler, Entry entry) {}

    // Only the current annotated handler can expose a mutable action. A historical
    // service snapshot may contain the same URL with a different handler.
    private List<Binding> bindings() {
        Map<Route, Target> targets = new HashMap<>();
        mappings.orderedStream().forEach(mapping -> mapping.getHandlerMethods().forEach((info, handler) -> {
            var log = declaration(handler);
            if (log == null) return;
            String provenance = InterfaceResourceDescriptor.provenance(handler);
            var target = new Target(InterfaceResourceDescriptor.handlerIdentity(handler), log);
            for (String path : info.getPatternValues()) {
                var methods = info.getMethodsCondition().getMethods();
                for (var method : methods) targets.put(new Route(method.name(), path, provenance), target);
            }
        }));
        if (targets.isEmpty()) return List.of();
        var paths = targets.keySet().stream().map(Route::path).distinct().toList();
        return db.query("""
                select http_method,normalized_path,handler_provenance,resource_id,log_action,log_action_version
                """ + ACTIVE + " and normalized_path in (:paths)", Map.of("paths", paths), (rs, i) -> {
            var route = new Route(rs.getString(1), rs.getString(2), rs.getString(3));
            Target target = targets.get(route);
            if (target == null) return null;
            return new Binding(route.method(), route.path(), target.handler(), new Entry(
                    rs.getString(4), target.log().table(), target.log().field(), rs.getString(5), rs.getLong(6)));
        }).stream().filter(Objects::nonNull).toList();
    }

    @Override
    public Map<String, Entry> entries(List<InterfaceResourceDescriptor> resources) {
        var result = new HashMap<String, Entry>();
        var bindings = bindings();
        for (var item : resources) {
            if (!item.source().equals("MVC") || !item.contextId().equals("application")) continue;
            var matches = bindings.stream().filter(b -> b.method().equals(item.httpMethod())
                    && b.path().equals(item.normalizedPath()) && b.handler().equals(item.handler())).toList();
            if (matches.size() == 1) result.put(item.key(), matches.getFirst().entry());
        }
        return result;
    }

    @Override
    public void update(String resourceId, String action, long version) {
        var binding = bindings().stream().filter(b -> b.entry().resourceId().equals(resourceId)).findFirst()
                .orElseThrow(() -> SummerException.withMessage(CommonReturnCode.NOT_FOUND, "当前接口未启用操作日志"));
        if (db.update("""
                update summer_interface_resource set log_action=?, log_action_version=log_action_version+1
                where resource_id=? and active=true and http_method=? and normalized_path=? and log_action_version=?
                """, action.strip(), resourceId, binding.method(), binding.path(), version) != 1)
            throw SummerException.withMessage(CommonReturnCode.CONFLICT, "接口或操作名称已变更，请刷新后重试");
    }
}
