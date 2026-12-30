package com.abluepoint.summer.sample.resource;

import com.abluepoint.summer.plugin.spi.PublishedConfiguration;
import org.springframework.security.core.Authentication;

/** The HTTP dispatcher supplies the authenticated caller and the matched domain. Never exported to bundles. */
public interface PluginConfigurationSource {
    PublishedConfiguration forCaller(String tenantId, Authentication actor);
}
