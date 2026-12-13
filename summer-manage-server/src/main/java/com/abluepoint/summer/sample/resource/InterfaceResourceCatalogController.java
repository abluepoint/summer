package com.abluepoint.summer.sample.resource;

import com.abluepoint.summer.mvc.annotation.Field;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.common.response.ApiResponse;
import com.abluepoint.summer.mvc.api.RawResponse;
import com.abluepoint.summer.mvc.request.RequestIdAccessor;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestParam;
import com.abluepoint.summer.mvc.validate.FieldValues;
import org.springframework.web.bind.annotation.RestController;


@RestController

final class InterfaceResourceCatalogController {

    private final InterfaceResourceCatalogService service;
    private final RequestIdAccessor requestIdAccessor;
    private final InterfaceResourceHistory history;

    private final InterfaceServiceDirectory directory;

    InterfaceResourceCatalogController(
            InterfaceResourceCatalogService service,
            RequestIdAccessor requestIdAccessor, InterfaceResourceHistory history, InterfaceServiceDirectory directory
    ) {
        this.service = service;
        this.requestIdAccessor = requestIdAccessor;
        this.history = history;
        this.directory = directory;
    }

    @Field(param = "page", required = false, style = "requestIntegerParameterStyle")
    @Field(param = "size", required = false, style = "requestIntegerParameterStyle")
    @Field(param = "revision", required = false, style = "requestLongParameterStyle")
    @Field(param = "refresh", required = false, style = "mvcBooleanParameterStyle")
    @Field(param = "directory", required = false, style = "booleanStyle")
    @Field(param = "path", required = false, style = "requestTextStyle")
    @Field(param = "policy", required = false, style = "requestTextStyle")
    @Field(param = "serviceName", required = false, style = "requestTextStyle")
    @Field(param = "serviceCode", required = false, style = "requestTextStyle")
    @GetMapping("/api/v1/platform/interface-resources")
    @RawResponse
    ResponseEntity<?> read(
            Authentication authentication,
            HttpServletRequest request,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size,
            @RequestParam(required = false) Long revision,
            @RequestParam(defaultValue = "false") boolean refresh
    ) {
        String requestId = requestIdAccessor.currentRequestId();
        try {
            if ("true".equals(request.getParameter("directory"))) {
                var result = directory.page(authentication, page == null ? 0 : page, size == null ? 10 : size,
                        revision, request.getParameter("path"), request.getParameter("policy"), request.getParameter("serviceName"), request.getParameter("serviceCode"));
                return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
                        .header("X-Request-Id", requestId).body(ApiResponse.success(result, requestId));
            }
            Object view;
            String etag;
            if (page != null || size != null) {
                var slice = service.readPage(authentication, page == null ? 0 : page, size == null ? 10 : size, revision, refresh);
                view = slice;
                etag = "\"" + slice.revision() + "-p" + slice.page() + "-s" + slice.size() + "\"";
            } else {
                var catalog = service.read(authentication);
                view = catalog;
                etag = "\"" + catalog.revision() + "\"";
            }
            if (etag.equals(request.getHeader("If-None-Match"))) {
                return ResponseEntity.status(HttpStatus.NOT_MODIFIED)
                        .eTag(etag)
                        .header("X-Request-Id", requestId)
                        .build();
            }
            return ResponseEntity.ok()
                    .eTag(etag)
                    .header("X-Request-Id", requestId)
                    .body(ApiResponse.success(view, requestId));
        } catch (AccessDeniedException exception) {
            throw SummerException.withMessage(CommonReturnCode.FORBIDDEN, exception.getMessage(), exception);
        } catch (IllegalArgumentException invalid) {
            throw SummerException.withMessage(InterfaceResourceReturnCode.PAGE_INVALID, invalid.getMessage(), invalid);
        }
    }
    @PutMapping("/api/v1/platform/interface-resources/log-action")
    @Field(param = "resourceId", style = "interfaceResourceIdStyle")
    @Field(param = "action", style = "interfaceLogActionStyle")
    @Field(param = "version", style = "interfaceLogVersionStyle")
    java.util.Map<String, Boolean> updateLogAction(Authentication actor, FieldValues fields) {
        directory.updateLogAction(actor, fields.get("resourceId", String.class),
                fields.get("action", String.class), fields.get("version", Long.class));
        return java.util.Map.of("saved", true);
    }

    record ServiceRefresh(String serviceCode, String serviceName) {}

    @Field(param = "serviceCode", required = false, nullable = true, style = "requestTextStyle")
    @Field(param = "serviceName", required = false, nullable = true, style = "requestTextStyle")
    @org.springframework.web.bind.annotation.PostMapping("/api/v1/platform/interface-resources/refresh")
    @RawResponse
    ResponseEntity<?> refresh(Authentication actor, @org.springframework.web.bind.annotation.RequestBody ServiceRefresh input) {
        String requestId = requestIdAccessor.currentRequestId();
        try {
            return ResponseEntity.ok().header("X-Request-Id", requestId)
                    .body(ApiResponse.success(directory.refresh(actor, input.serviceCode(), input.serviceName()), requestId));
        } catch (AccessDeniedException denied) {
            throw SummerException.withMessage(CommonReturnCode.FORBIDDEN, "Interface refresh denied", denied);
        } catch (IllegalArgumentException invalid) {
            throw SummerException.withMessage(InterfaceResourceReturnCode.PAGE_INVALID, invalid.getMessage(), invalid);
        }
    }

    @Field(param = "page", required = false, style = "requestIntegerParameterStyle")
    @Field(param = "size", required = false, style = "requestIntegerParameterStyle")
    @GetMapping("/api/v1/platform/interface-resources/history")
    @RawResponse
    ResponseEntity<?> history(Authentication authentication, @RequestParam(defaultValue = "0") int page,
                              @RequestParam(defaultValue = "20") int size) {
        return historyResponse(authentication, () -> java.util.Map.of("items", history.list(page, size), "page", page, "size", size, "total", history.count()));
    }

    @Field(param = "revision", style = "requestLongParameterStyle")
    @Field(param = "page", required = false, style = "requestIntegerParameterStyle")
    @Field(param = "size", required = false, style = "requestIntegerParameterStyle")
    @GetMapping("/api/v1/platform/interface-resources/history/{revision}")
    @RawResponse
    ResponseEntity<?> revision(Authentication authentication, @PathVariable long revision,
                               @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return historyResponse(authentication, () -> page == null && size == null ? history.read(revision)
                : InterfaceResourceCatalogPage.of(history.read(revision), page == null ? 0 : page, size == null ? 10 : size));
    }

    @Field(param = "from", style = "requestLongParameterStyle")
    @Field(param = "to", style = "requestLongParameterStyle")
    @GetMapping("/api/v1/platform/interface-resources/diff")
    @RawResponse
    ResponseEntity<?> diff(Authentication authentication, @RequestParam long from, @RequestParam long to) {
        return historyResponse(authentication, () -> history.diff(from, to));
    }

    private ResponseEntity<?> historyResponse(Authentication authentication, java.util.function.Supplier<?> value) {
        String requestId = requestIdAccessor.currentRequestId();
        try {
            service.requireRead(authentication);
            return ResponseEntity.ok().header("X-Request-Id", requestId).body(ApiResponse.success(value.get(), requestId));
        } catch (AccessDeniedException denied) {
            throw SummerException.withMessage(CommonReturnCode.FORBIDDEN, "Interface resource catalog denied", denied);
        } catch (IllegalArgumentException invalid) {
            throw SummerException.withMessage(InterfaceResourceReturnCode.HISTORY_INVALID, invalid.getMessage(), invalid);
        }
    }

}
