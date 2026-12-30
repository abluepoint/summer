package com.abluepoint.summer.sample.authorization.api.permission;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.annotation.FieldList;
import com.abluepoint.summer.common.response.ApiResponse;
import com.abluepoint.summer.mvc.api.RawResponse;
import com.abluepoint.summer.mvc.request.RequestIdAccessor;
import com.abluepoint.summer.sample.authorization.application.permission.MenuCatalogService;
import com.abluepoint.summer.sample.authorization.application.permission.PermissionManagementGuard;
import com.abluepoint.summer.sample.authorization.application.permission.PermissionService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RawResponse
@RequestMapping("/api/v1/platform")
public class MenuDirectoryController {
  private final MenuCatalogService menus;
  private final PermissionManagementGuard guard;
  private final RequestIdAccessor rid;

  public MenuDirectoryController(
      MenuCatalogService menus, PermissionManagementGuard guard, RequestIdAccessor rid) {
    this.menus = menus;
    this.guard = guard;
    this.rid = rid;
  }

  @GetMapping({"/authorization/menu-directory", "/authorization/menu-layout"})
  public Object directory(HttpServletRequest r, Authentication a) {
    var domain = PermissionController.domain(r);
    guard.require(domain, a, false);
    if (r.getRequestURI().endsWith("/menu-layout")) requirePlatform(domain);
    var body = available(() -> menus.read(domain, false));
    return ResponseEntity.ok()
        .eTag("\"" + body.get("manifestVersion") + "\"")
        .body(ApiResponse.success(body, rid.currentRequestId()));
  }

  @GetMapping("/authorization/menu-manifest")
  public Object manifest(HttpServletRequest r, Authentication a) {
    var domain = PermissionController.domain(r);
    requirePlatform(domain);
    guard.require(domain, a, false);
    var body = available(() -> menus.read(domain, true));
    return ResponseEntity.ok()
        .eTag("\"" + body.get("manifestVersion") + "\"")
        .body(ApiResponse.success(body, rid.currentRequestId()));
  }

  @Field(param = "manifestVersion", style = "requestLongStyle")
  @FieldList(param = "groups", required = false, minSize = 0, maxSize = 1000, items = {
      @Field(param = "groupId", style = "menuGroupIdStyle"),
      @Field(param = "clientCode", style = "menuClientStyle"),
      @Field(param = "name", style = "menuGroupNameStyle"),
      @Field(param = "sortOrder", style = "menuGroupOrderStyle")
  })
  @FieldList(param = "items", minSize = 0, maxSize = 10000, items = {
      @Field(param = "menuId", style = "requestTextStyle"),
      @Field(param = "parentMenuId", required = false, nullable = true, style = "requestTextStyle"),
      @Field(param = "path", required = false, nullable = true, style = "requestTextStyle"),
      @Field(param = "titleKey", required = false, nullable = true, style = "requestTextStyle"),
      @Field(param = "iconKey", required = false, nullable = true, style = "requestTextStyle"),
      @Field(param = "sortOrder", required = false, nullable = true, style = "requestIntegerStyle"),
      @Field(param = "clientCode", required = false, nullable = true, style = "requestTextStyle"),
      @Field(param = "groupId", required = false, nullable = true, style = "menuGroupIdStyle"),
      @Field(param = "navigationArea", required = false, style = "menuNavigationAreaStyle"),
      @Field(param = "enabled", required = false, nullable = true, style = "booleanStyle")
  })
  @Field(param = "layoutVersions", required = false, nullable = true, style = "requestObjectStyle")
  @PutMapping("/authorization/menu-manifest")
  public Object publish(
      HttpServletRequest r,
      Authentication a,
      @RequestBody Map<String, Object> body,
      @RequestHeader(value = "If-Match", required = false) String match,
      @RequestHeader(value = "Idempotency-Key", required = false) String key) {
    var domain = PermissionController.domain(r);
    guard.require(domain, a, true);
    return result(
        available(
            () ->
                menus.mutate(domain, a.getName(), null, body, match, key, rid.currentRequestId())));
  }

  @Field(param = "menuId", style = "requestTextStyle")
  @Field(param = "enabled", required = false, nullable = true, style = "booleanStyle")
  @Field(param = "parentMenuId", required = false, nullable = true, style = "requestTextStyle")
  @Field(param = "sortOrder", required = false, nullable = true, style = "requestIntegerStyle")
  @PatchMapping("/authorization/menu-layout")
  public Object layout(
      HttpServletRequest r,
      Authentication a,
      @RequestParam String menuId,
      @RequestBody Map<String, Object> body,
      @RequestHeader(value = "If-Match", required = false) String match,
      @RequestHeader(value = "Idempotency-Key", required = false) String key) {
    var domain = PermissionController.domain(r);
    guard.require(domain, a, true);
    return result(
        available(
            () ->
                menus.mutate(
                    domain, a.getName(), menuId, body, match, key, rid.currentRequestId())));
  }

  private static void requirePlatform(com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain domain) {
    if (!domain.equals(com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain.platform()))
      throw new org.springframework.security.access.AccessDeniedException("Menus are managed by the platform");
  }

  private <T> T available(java.util.function.Supplier<T> operation) {
    try {
      return operation.get();
    } catch (org.springframework.dao.DataAccessException
        | org.springframework.transaction.TransactionException failure) {
      throw com.abluepoint.summer.common.error.SummerException.withMessage(
          com.abluepoint.summer.sample.error.SampleTransportReturnCode.DEPENDENCY_UNAVAILABLE,
          "Current menu metadata unavailable");
    }
  }

  private Object result(PermissionService.Result result) {
    return ResponseEntity.status(result.status())
        .eTag("\"" + result.version() + "\"")
        .body(ApiResponse.success(result.body(), rid.currentRequestId()));
  }
}
