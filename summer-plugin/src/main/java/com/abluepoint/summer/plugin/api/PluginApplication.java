package com.abluepoint.summer.plugin.api;

import com.abluepoint.summer.plugin.spi.PluginAccess;
import com.abluepoint.summer.plugin.spi.PluginTask;
import com.abluepoint.summer.plugin.spi.PluginRequest;

import java.util.Map;
import java.util.Set;

/** Host-side adapter. The OSGi runtime owns its lifetime and drains calls before closing it. */
public interface PluginApplication extends AutoCloseable {
    interface Factory {
        String type();
        Set<String> imports();
        PluginApplication open(ClassLoader bundleLoader, PluginSnapshot descriptor);
    }

    Map<String, String> handlers();
    Object invoke(String endpoint, PluginRequest request, PluginAccess access);
    void executeTask(PluginTask.Context task);
    boolean ready();
    @Override void close();
}
