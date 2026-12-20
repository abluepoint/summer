package com.abluepoint.summer.verification;

import com.abluepoint.summer.plugin.spi.*;
import org.osgi.framework.*;
import java.util.Hashtable;
import java.util.Map;

public final class DemoEndpoint implements BundleActivator, PluginEndpoint {
    @Override public void start(BundleContext context) {
        var attributes = new Hashtable<String, Object>();
        attributes.put("summer.endpoint.id", "echo");
        context.registerService(PluginEndpoint.class, this, attributes);
    }

    @Override public void stop(BundleContext context) {}
    @Override public void verify() {}
    @Override public PluginResult invoke(PluginRequest request, PluginAccess access) {
        return new PluginResult(Map.of("request", request.requestId()));
    }
}
