package com.abluepoint.summer.plugin.consumer;

import example.assets.Hello;
import com.abluepoint.summer.plugin.spi.*;
import org.osgi.framework.*;
import java.util.Hashtable;
import java.util.Map;

public final class Activator implements BundleActivator, PluginEndpoint {
    private ServiceRegistration<PluginEndpoint> registration;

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
        return new PluginResult(Map.of("api", Hello.answer(), "record", access.read("asset")));
    }
}
