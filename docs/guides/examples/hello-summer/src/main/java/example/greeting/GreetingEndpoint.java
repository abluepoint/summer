package example.greeting;

import com.abluepoint.summer.plugin.spi.PluginAccess;
import com.abluepoint.summer.plugin.spi.PluginEndpoint;
import com.abluepoint.summer.plugin.spi.PluginRequest;
import com.abluepoint.summer.plugin.spi.PluginResult;
import org.osgi.framework.BundleActivator;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceRegistration;

import java.util.Hashtable;
import java.util.Map;

public final class GreetingEndpoint implements BundleActivator, PluginEndpoint {
    private ServiceRegistration<PluginEndpoint> registration;

    @Override public void start(BundleContext context) {
        var attributes = new Hashtable<String, Object>();
        attributes.put("summer.endpoint.id", "greet");
        registration = context.registerService(PluginEndpoint.class, this, attributes);
    }

    @Override public void stop(BundleContext context) {
        if (registration != null) registration.unregister();
    }

    @Override public void verify() {
        // No external dependencies to check. Keep this method free of writes.
    }

    @Override public PluginResult invoke(PluginRequest request, PluginAccess access) {
        String name = (String) request.fields().get("name");
        return new PluginResult(Map.of("message", "你好，" + name.strip() + "！"));
    }
}
