package com.abluepoint.summer.sample.resource;

import org.springframework.security.core.Authentication;
import java.util.function.Supplier;

/** The caller supplies no route, domain or grant. Each source has a fixed installed transport. */
public interface PluginConfigurationGate {
    enum Source { DICTIONARY, PARAMETER }
    <T> T read(String tenantId, Authentication actor, Source source, Supplier<T> query);
}
