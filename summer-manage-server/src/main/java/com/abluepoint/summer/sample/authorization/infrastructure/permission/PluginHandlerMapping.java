package com.abluepoint.summer.sample.authorization.infrastructure.permission;

import com.abluepoint.summer.common.response.ApiResponse;
import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.mvc.api.RawResponse;
import com.abluepoint.summer.mvc.interceptor.FieldValidationInterceptor;
import com.abluepoint.summer.mvc.request.ServletRequestIdAccessor;
import com.abluepoint.summer.plugin.api.PluginInvocation;
import com.abluepoint.summer.sample.authorization.application.data.DataReadService;
import com.abluepoint.summer.sample.error.IdempotencyKey;
import com.abluepoint.summer.plugin.spi.PluginRequest;
import com.abluepoint.summer.plugin.spi.PublishedConfiguration;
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
import org.springframework.security.core.context.SecurityContextHolder;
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
    private final ObjectProvider<ManagedInterfaceRequestGuard> authorization;
    private final ObjectProvider<PluginConfigurationSource> configuration;
    private final ObjectProvider<DataReadService> data;
    private final ObjectProvider<PluginBusinessAudits> audits;
    private final ObjectProvider<PluginRecordSource> records;
    private final HandlerMethod handler;

    PluginHandlerMapping(PluginPublications catalog, ObjectProvider<FieldValidationInterceptor> validation,
                         ObjectProvider<ManagedInterfaceRequestGuard> authorization,
                         ObjectProvider<PluginConfigurationSource> configuration,
                         ObjectProvider<DataReadService> data, ObjectProvider<PluginBusinessAudits> audits,
                         ObjectProvider<PluginRecordSource> records)
            throws NoSuchMethodException {
        this.catalog = catalog;
        this.validation = validation;
        this.authorization = authorization;
        this.configuration = configuration;
        this.data = data;
        this.audits = audits;
        this.records = records;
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
        String required = scope + ("GET".equals(op.method()) ? "read" : "write");
        if (!ManagedConsumerAccess.delegated(actor, required))
            throw new SummerException(CommonReturnCode.FORBIDDEN, List.of(new SummerException.Violation("scope", required)));
        var fields = validation.getObject().validate(request, handler, op.fields());
        var values = new LinkedHashMap<>(fields.asMap());
        values.remove("enterpriseId");
        String requestId = ServletRequestIdAccessor.requestId(request);
        String tenantId = "TENANT".equals(selected.domain().kind()) ? selected.domain().id() : null;
        boolean journaled = entry.snapshot().journaled(op.id());
        var file = entry.snapshot().fileGrants().get(op.id());
        boolean upload = file != null && file.action() == com.abluepoint.summer.plugin.api.PluginFileGrant.Action.UPLOAD;
        String content = upload ? (String)values.remove("content") : null;
        String key = request.getHeader("Idempotency-Key");
        if (journaled || upload) {
            IdempotencyKey.require(key, 128);
            if (!key.matches("[A-Za-z0-9._:-]+") || Collections.list(request.getHeaders("Idempotency-Key")).size() != 1)
                throw IdempotencyKey.invalid();
        }
        var access = new PluginInvocation() {
            @Override public Command command() {
                if (!journaled) throw denied();
                return new Command(entry.installId(), actor.getName(), entry.version(), entry.revision().revision(), key);
            }
            @Override public Map<String, ?> read(String id) {
                if (tenantId == null || id == null || !id.equals(values.get("id"))
                        || !entry.snapshot().details().containsKey(op.id())) throw denied();
                return records.getObject().detail(new PluginRecordSource.Call(entry,op.id(),tenantId,
                        actor.getName(),delegation(actor,required),id,this));
            }
            @Override public void requireActive() {
                if (SecurityContextHolder.getContext().getAuthentication() != actor || selected(request) != selected
                        || !ManagedConsumerAccess.delegated(actor, required)) throw denied();
                if (tenantId != null) checkTenant(request, tenantId);
                if (!authorization.getObject().verify(request, handler)) throw denied();
                catalog.current(entry);
            }
            @Override public PublishedConfiguration configuration() {
                return configuration.getObject().forCaller(tenantId, actor);
            }
            @Override public Records records(String resource, String action) {
                var table = entry.snapshot().dataResources().stream().filter(candidate -> candidate.id().equals(resource))
                        .findFirst().orElseThrow(PluginHandlerMapping::denied);
                if (table.scope() == null || tenantId == null) throw denied();
                boolean allowed = switch (action) {
                    case "read" -> table.read().contains(op.id());
                    case "create" -> table.write().contains(op.id()) && op.method().equals("POST");
                    case "update" -> table.write().contains(op.id()) && Set.of("PUT","PATCH").contains(op.method());
                    case "delete" -> table.write().contains(op.id()) && op.method().equals("DELETE");
                    default -> false;
                };
                if (!allowed) throw denied();
                return data.getObject().plugin(selected.domain(), actor, entry.installId(), table, action);
            }
        };
        var result = catalog.current(entry).invokeHttp(entry.revision(), op.id(),
                new PluginRequest(requestId, values, tenantId), access);
        if (file != null) {
            String id = Objects.toString(values.get("id"),null);
            String reference = Objects.toString(values.get("reference"),null);
            if (!(result instanceof Map<?,?> intent) || !file.action().name().equals(intent.get("action"))
                    || id == null || !id.equals(intent.get("id")) || !Objects.equals(reference,intent.get("reference")))
                throw denied();
            var call = new PluginRecordSource.Call(entry,op.id(),tenantId,actor.getName(),delegation(actor,required),id,access);
            result = records.getObject().attachment(call,reference,Objects.toString(values.get("name"),null),content,key);
        }
        if (journaled) audits.getObject().afterCommit(entry);
        access.requireActive();
        return ApiResponse.success(result, requestId);
    }

    private static String delegation(Authentication actor, String scope) {
        String client = actor instanceof org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken jwt
                ? jwt.getToken().getClaimAsString("client_id") : null;
        var roles = actor.getAuthorities().stream().map(a -> a.getAuthority()).filter(Objects::nonNull).sorted();
        return com.abluepoint.summer.cache.CacheScope.digest(actor.getClass().getName(),client,scope,
                com.abluepoint.summer.cache.CacheScope.digest(roles.toArray(String[]::new)));
    }

    private static AccessDeniedException denied() {
        return new AccessDeniedException("Current plugin operation and revision required");
    }
}
