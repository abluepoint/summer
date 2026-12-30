package com.abluepoint.summer.plugin.consumer;

import example.assets.Hello;
import com.abluepoint.summer.plugin.spi.*;
import org.osgi.framework.*;
import java.util.Hashtable;
import java.util.Map;

public final class Activator implements BundleActivator, PluginEndpoint {
    private ServiceRegistration<PluginEndpoint> registration;
    private PublishedConfiguration previous;

    @Override public void start(BundleContext context) {
        var properties = new Hashtable<String, Object>();
        properties.put("summer.endpoint.id", "detail");
        registration = context.registerService(PluginEndpoint.class, this, properties);
    }
    @Override public void stop(BundleContext context) { }
    @Override public void verify() {
        if (!Hello.answer().equals("shared-ok")) throw new IllegalStateException("Shared package failure");
    }
    @Override public PluginResult invoke(PluginRequest request, PluginAccess access) {
        if ("unregister".equals(request.requestId())) registration.unregister();
        if ("remember".equals(request.requestId())) {
            previous = access.configuration();
            return new PluginResult(Map.of("limit", previous.integer("asset.name.max-length")));
        }
        if ("expired".equals(request.requestId()))
            return new PluginResult(Map.of("limit", previous.integer("asset.name.max-length")));
        if ("undeclared".equals(request.requestId()))
            return new PluginResult(Map.of("limit", access.configuration().integer("other.limit")));
        return new PluginResult(Map.of("api", Hello.answer(), "record", access.read("asset")));
    }
}
