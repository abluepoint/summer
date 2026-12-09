package com.abluepoint.summer.sample.authorization.api.security;

import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.*;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.util.pattern.PathPatternParser;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AuthorizationRequestInterceptorTest {
  @AfterEach void clearContext() {
    SecurityContextHolder.clearContext();
    org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
  }
  private JwtAuthenticationToken authenticate(String tenant) {
    var auth=new JwtAuthenticationToken(Jwt.withTokenValue("test").header("alg","none").subject("reader")
        .claim("enterprise_memberships",tenant==null?List.of():List.of(Map.of("enterpriseId",tenant,"status","ACTIVE"))).build());
    SecurityContextHolder.getContext().setAuthentication(auth); return auth;
  }
  private HandlerMethod handler() throws Exception { return new HandlerMethod(new WidgetController(),WidgetController.class.getDeclaredMethod("read")); }

  @Test void globalConfigurationAliasUsesPlatformEvenWithAnActiveEnterprise() throws Exception {
    authenticate("ent-north");
    var request=new MockHttpServletRequest("GET","/api/system-parameters");
    Class<?> owner=Class.forName("com.abluepoint.summer.sample.systemparameter.SystemParameterController");
    var method=Arrays.stream(owner.getDeclaredMethods()).filter(m->m.getName().equals("list")).findFirst().orElseThrow();
    request.setAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE,new HandlerMethod(mock(owner),method));
    org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(new org.springframework.web.context.request.ServletRequestAttributes(request));
    assertThat(ManagedRequestAuthorization.domain(request)).isEqualTo(Domain.platform());
  }
  @Test void missingMatchedMappingFailsClosedInsteadOfAuthorizingConcreteUri() throws Exception {
    authenticate("ent-acme");
    var request=new MockHttpServletRequest("GET","/api/widgets/one");
    assertThatThrownBy(()->new AuthorizationRequestInterceptor(null, null).preHandle(request,new MockHttpServletResponse(),handler()))
        .isInstanceOf(AccessDeniedException.class).hasMessage("Matched resource mapping is unavailable");

  }
  @ParameterizedTest @ValueSource(strings={"/api/widgets/one","/api/widgets/menu-manifest"})
  void missingEnterpriseContextNeverFallsBackToTheSampleTenant(String uri) throws Exception {
    authenticate(null);
    var request=new MockHttpServletRequest("GET",uri); request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE,"/api/widgets/{widgetId}");
    assertThatThrownBy(()->new AuthorizationRequestInterceptor(null, null).preHandle(request,new MockHttpServletResponse(),handler()))
        .isInstanceOf(AccessDeniedException.class).hasMessage("Current managed resource adapter required");

  }
  @Test void foreignEnterpriseDoesNotSelectTheTenantForGlobalBusinessOrPlatformResources() throws Exception {
    authenticate("ent-other"); var request=new MockHttpServletRequest("GET","/api/widgets/one");
    request.setAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE,handler());
    request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE,"/api/widgets/{widgetId}");
    assertThat(ManagedRequestAuthorization.domain(request)).isNull();
    request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE,"/api/v1/platform/interface-resources");
    assertThat(ManagedRequestAuthorization.domain(request)).isEqualTo(Domain.platform());
  }
  @Test void parsedPatternIsPassedUnchangedToTheCurrentFinalHandlerGuard() throws Exception {
    var current=mock(ManagedRequestAuthorization.class); var auth=authenticate("ent-acme");
    var request=new MockHttpServletRequest("GET","/api/widgets/one"); var handler=handler();
    var pattern=new PathPatternParser().parse("/api/widgets/{widgetId}"); request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE,pattern);
    when(current.finalHandler(request,handler,auth)).thenReturn(true);
    assertThat(new AuthorizationRequestInterceptor(null, current).preHandle(request,new MockHttpServletResponse(),handler)).isTrue();
    assertThat(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE)).isSameAs(pattern);
    verify(current).finalHandler(request,handler,auth);
  }
  @Test void onlyTheExactRatholePairingHandlerCanUseItsOwnCredential() throws Exception {
    var guard = new AuthorizationRequestInterceptor(null, mock(ManagedRequestAuthorization.class));
    var owner = Class.forName("com.abluepoint.summer.sample.connection.RatholeAgentController");
    var bean = mock(owner);
    var pair = new HandlerMethod(bean, owner.getDeclaredMethod("pair",
        com.abluepoint.summer.mvc.validate.FieldValues.class, String.class));
    var poll = new HandlerMethod(bean, owner.getDeclaredMethod("poll", String.class));
    String route = "/api/v1/public/rathole-pairing/{id}";
    var request = new MockHttpServletRequest("POST",
        "/api/v1/public/rathole-pairing/aaaaaaaa-aaaa-4aaa-aaaa-aaaaaaaaaaaa");
    request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, new PathPatternParser().parse(route));
    var response = new MockHttpServletResponse();

    assertThat(guard.preHandle(request, response, pair)).isTrue();
    assertThatThrownBy(() -> guard.preHandle(request, response, handler())).isInstanceOf(AccessDeniedException.class);
    assertThatThrownBy(() -> guard.preHandle(request, response, poll)).isInstanceOf(AccessDeniedException.class);
    request.setMethod("GET");
    assertThatThrownBy(() -> guard.preHandle(request, response, pair)).isInstanceOf(AccessDeniedException.class);
  }
  static class WidgetController { public void read() {} }
}
