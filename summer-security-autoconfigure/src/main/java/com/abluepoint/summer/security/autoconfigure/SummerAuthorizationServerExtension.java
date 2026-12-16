package com.abluepoint.summer.security.autoconfigure;

import org.springframework.security.config.annotation.web.configurers.oauth2.server.authorization.OAuth2AuthorizationServerConfigurer;

/**
 * Applied exclusively to Summer's authorization-server chain. A global Spring
 * Customizer bean would also configure unrelated application filter chains.
 */
@FunctionalInterface
public interface SummerAuthorizationServerExtension {
    void customize(OAuth2AuthorizationServerConfigurer server);
}
