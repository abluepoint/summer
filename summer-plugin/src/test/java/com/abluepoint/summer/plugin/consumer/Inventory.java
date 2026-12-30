package com.abluepoint.summer.plugin.consumer;

import example.assets.Hello;
import com.abluepoint.summer.plugin.spi.*;
import java.util.Map;

/** Bundle code for core class-loader tests. The real MVC adapter is covered in summer-plugin-spring. */
public final class Inventory {
    private PublishedConfiguration previous;

    public Map<String, ?> detail(PluginRequest request, PluginAccess access) {
        if ("remember".equals(request.requestId())) {
            previous = access.configuration();
            return Map.of("limit", previous.integer("asset.name.max-length"));
        }
        if ("expired".equals(request.requestId()))
            return Map.of("limit", previous.integer("asset.name.max-length"));
        if ("undeclared".equals(request.requestId()))
            return Map.of("limit", access.configuration().integer("other.limit"));
        return Map.of("api", Hello.answer(), "record", access.read("asset"));
    }
}
