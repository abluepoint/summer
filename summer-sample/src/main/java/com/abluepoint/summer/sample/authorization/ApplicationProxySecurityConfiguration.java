package com.abluepoint.summer.sample.authorization;

import com.abluepoint.summer.security.autoconfigure.SummerSecurityProperties;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.savedrequest.HttpSessionRequestCache;

import java.net.URI;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "summer.security.authorization-server", name = "enabled", havingValue = "true")
@ConditionalOnProperty(prefix = "summer.security.storage", name = "oauth-client", havingValue = "jdbc")
class ApplicationProxySecurityConfiguration {
    @Bean
    @Order(2)
    SecurityFilterChain applicationProxySecurityFilterChain(HttpSecurity http, SecurityContextRepository sessions,
            SummerSecurityProperties security, JdbcSummerOAuthClientStore clients, ApplicationProxy proxy) throws Exception {
        var authorization = security.getAuthorizationServer();
        var publicOrigin = ApplicationProxy.origin(URI.create(authorization.getIssuer()));
        var publicAddress = URI.create(publicOrigin);
        var login = new LoginUrlAuthenticationEntryPoint(authorization.getLoginPage());
        var cache = new HttpSessionRequestCache() {
            @Override
            public void saveRequest(HttpServletRequest request, HttpServletResponse response) {
                super.saveRequest(publicRequest(request, publicAddress), response);
            }

            @Override
            public HttpServletRequest getMatchingRequest(HttpServletRequest request, HttpServletResponse response) {
                return super.getMatchingRequest(publicRequest(request, publicAddress), response);
            }
        };
        cache.setMatchingRequestParameterName(null);
        cache.setRequestMatcher(request -> "GET".equals(request.getMethod()));
        http.securityMatcher("/apps", "/apps/**")
                .securityContext(context -> context.securityContextRepository(sessions))
                .requestCache(requests -> requests.requestCache(cache))
                .csrf(csrf -> csrf.disable())
                .exceptionHandling(exceptions -> exceptions.authenticationEntryPoint((request, response, failure) -> {
                    if ("GET".equals(request.getMethod())) login.commence(request, response, failure);
                    else response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                }))
                .authorizeHttpRequests(requests -> requests.anyRequest().authenticated())
                .addFilterAfter((Filter) (rawRequest, rawResponse, chain) -> {
                    var request = (HttpServletRequest) rawRequest;
                    var response = (HttpServletResponse) rawResponse;
                    if (!ApplicationProxy.mayForward(request, response, publicOrigin)) return;
                    String path = request.getRequestURI().substring(request.getContextPath().length());
                    if (!path.startsWith(ApplicationProxy.PREFIX)) {
                        response.setStatus(HttpServletResponse.SC_NOT_FOUND);
                        return;
                    }
                    int slash = path.indexOf('/', ApplicationProxy.PREFIX.length());
                    String servicePath = slash == -1 ? path : path.substring(0, slash);
                    if (!servicePath.matches("/apps/[a-z0-9][a-z0-9-]{0,63}")) {
                        response.setStatus(HttpServletResponse.SC_NOT_FOUND);
                        return;
                    }
                    String subject = SecurityContextHolder.getContext().getAuthentication().getName();
                    var route = clients.proxyRoute(servicePath, subject);
                    if (route == null) {
                        response.setStatus(HttpServletResponse.SC_NOT_FOUND);
                    } else if (!route.member()) {
                        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                    } else {
                        response.setHeader("Cache-Control", "no-store");
                        proxy.forward(request, response, servicePath, path, route.serviceUrl());
                    }
                }, AuthorizationFilter.class);
        return http.build();
    }

    // The saved login destination must use the public origin even behind an HTTP development proxy.
    private static HttpServletRequest publicRequest(HttpServletRequest request, URI address) {
        return new HttpServletRequestWrapper(request) {
            @Override
            public String getScheme() {
                return address.getScheme();
            }

            @Override
            public String getServerName() {
                return address.getHost();
            }

            @Override
            public int getServerPort() {
                int port = address.getPort();
                return port != -1 ? port : ("https".equals(address.getScheme()) ? 443 : 80);
            }

            @Override
            public StringBuffer getRequestURL() {
                return new StringBuffer(address.toString()).append(getRequestURI());
            }
        };
    }
}
