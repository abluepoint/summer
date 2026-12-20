package com.abluepoint.summer.sample.authorization.infrastructure.permission;

import com.abluepoint.summer.common.response.ApiResponse;
import com.abluepoint.summer.mvc.api.RawResponse;
import com.abluepoint.summer.mvc.interceptor.FieldValidationInterceptor;
import com.abluepoint.summer.mvc.request.ServletRequestIdAccessor;
import com.abluepoint.summer.plugin.spi.PluginRequest;
import com.abluepoint.summer.sample.authorization.application.permission.ManagedConsumerAccess;
import com.abluepoint.summer.sample.authorization.domain.permission.InterfaceMapping;
import com.abluepoint.summer.sample.resource.*;
import com.abluepoint.summer.sample.resource.PluginPublications.Entry;
import com.abluepoint.summer.sample.resource.PluginPublications.Operation;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.MediaType;
import org.springframework.http.server.PathContainer;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.handler.AbstractHandlerMapping;

/** Select the same durable declaration during Security lookup and MVC dispatch. */
@Component
public final class PluginHandlerMapping extends AbstractHandlerMapping
        implements InterfaceRuntimeAdapter, InterfaceResourceContributor {
    private static final String SELECTED = PluginHandlerMapping.class.getName() + ".selected";
    private final PluginPublications catalog;
    private final ObjectProvider<FieldValidationInterceptor> validation;
    private final HandlerMethod handler;

    PluginHandlerMapping(PluginPublications catalog, ObjectProvider<FieldValidationInterceptor> validation)
            throws NoSuchMethodException {
        this.catalog = catalog;
        this.validation = validation;
        setOrder(1);
        handler = new HandlerMethod(this, "dispatch", HttpServletRequest.class, Authentication.class);
    }

    private record Selected(Entry entry, Operation operation, Domain domain, Map<String,String> variables) {}

    private static InterfaceMapping mapping(Entry entry, Operation op) {
        String identity = String.join("|", entry.publisher(), entry.id(), op.id(), op.handler(), op.dataAction());
        var conditions = Map.of("consumes", op.consumes().isEmpty()
                ? List.<String>of() : List.of(op.consumes()), "produces", List.of("application/json"));
        return new InterfaceMapping("application","OSGI",op.method(),op.pattern().getPatternString(),
                conditions,identity,entry.domain(),true);
    }

    @Override public List<InterfaceMapping> mappings() {
        return catalog.entries().stream()
                .flatMap(entry -> entry.operations().values().stream().map(op -> mapping(entry,op))).toList();
    }

    @Override public Optional<List<InterfaceResourceDescriptor>> mapping(HandlerMapping candidate) {
        if (candidate != this) return Optional.empty();
        return Optional.of(mappings().stream().map(m -> new InterfaceResourceDescriptor(m.method(),m.path(),
                m.handler(),"plugin",ResourceType.BUSINESS,SensitiveLevel.NORMAL,true,m.application(),m.source(),
                m.conditions(),"MANAGED_ROLE")).toList());
    }

    @Override protected Object getHandlerInternal(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if (!path.startsWith("/api/v1/") || !path.contains("/plugins/")) return null;
        var parsed = PathContainer.parsePath(path);
        for (Entry entry : catalog.entries()) {
            for (var op : entry.operations().values()) {
                if (!op.method().equals(request.getMethod())) continue;
                var match = op.pattern().matchAndExtract(parsed);
                if (match == null) continue;
                var variables = match.getUriVariables();
                String tenant = variables.get("enterpriseId");
                if (!match.getMatrixVariables().isEmpty() || path.contains("%") || !catalog.ready(entry)
                        || request.getHeader("X-HTTP-Method-Override") != null
                        || request.getParameter("_method") != null) throw denied();
                if (tenant != null) checkTenant(request,tenant);
                if (!op.consumes().isEmpty() && (request.getContentType() == null ||
                        !MediaType.APPLICATION_JSON.includes(MediaType.parseMediaType(request.getContentType())))) throw denied();
                if (op.consumes().isEmpty() && (request.getContentLengthLong() > 0
                        || request.getHeader("Transfer-Encoding") != null)) throw denied();
                if (!Collections.list(request.getHeaders("X-Plugin-Install-Id")).equals(List.of(entry.installId()))
                        || !Collections.list(request.getHeaders("X-Plugin-Revision"))
                        .equals(List.of(Long.toString(entry.revision().revision())))) throw denied();
                var selected = new Selected(entry,op,tenant == null ? Domain.platform() : Domain.tenant(tenant), variables);
                if (request.getAttribute(SELECTED) instanceof Selected first &&
                        (!first.entry().revision().equals(entry.revision()) || !first.domain().equals(selected.domain())
                                || !first.operation().id().equals(op.id()))) throw denied();
                request.setAttribute(SELECTED, selected);
                request.setAttribute(BEST_MATCHING_PATTERN_ATTRIBUTE, op.pattern());
                request.setAttribute(BEST_MATCHING_HANDLER_ATTRIBUTE, handler);
                request.setAttribute(URI_TEMPLATE_VARIABLES_ATTRIBUTE, variables);
                return handler;
            }
        }
        return null;
    }

    public static void checkTenant(HttpServletRequest request, String tenant) {
        for (String name : List.of("X-Tenant-Id", "X-Enterprise-Id"))
            if (Collections.list(request.getHeaders(name)).stream().anyMatch(v -> !tenant.equals(v))) throw denied();
    }

    @Override public Optional<Match> match(HttpServletRequest request, Object actual) {
        if (!handler.equals(actual)) return Optional.empty();
        var selected = selected(request);
        return Optional.of(new Match(mapping(selected.entry(),selected.operation()),selected.domain()));
    }

    private Selected selected(HttpServletRequest request) {
        if (!(request.getAttribute(SELECTED) instanceof Selected selected)
                || !selected.operation().method().equals(request.getMethod())
                || !selected.variables().equals(request.getAttribute(URI_TEMPLATE_VARIABLES_ATTRIBUTE))
                || !selected.operation().pattern().equals(request.getAttribute(BEST_MATCHING_PATTERN_ATTRIBUTE))) throw denied();
        return selected;
    }

    @ResponseBody @RawResponse
    public ApiResponse<?> dispatch(HttpServletRequest request, Authentication actor) {
        var selected = selected(request);
        var entry = selected.entry();
        var op = selected.operation();
        String scope = selected.domain().equals(Domain.platform()) ? "platform.plugins." : "enterprise.plugins.";
        if (!ManagedConsumerAccess.delegated(actor, scope + ("GET".equals(op.method()) ? "read" : "write"))) throw denied();
        var fields = validation.getObject().validate(request, handler, op.fields());
        var values = new LinkedHashMap<>(fields.asMap());
        values.remove("enterpriseId");
        String requestId = ServletRequestIdAccessor.requestId(request);
        var result = catalog.current(entry).invoke(entry.revision(),op.id(),new PluginRequest(requestId,values),
                ignored -> { throw new AccessDeniedException("No plugin data capability assigned"); });
        catalog.current(entry);
        return ApiResponse.success(result.values(), requestId);
    }

    private static AccessDeniedException denied() {
        return new AccessDeniedException("Current plugin operation and revision required");
    }
}
