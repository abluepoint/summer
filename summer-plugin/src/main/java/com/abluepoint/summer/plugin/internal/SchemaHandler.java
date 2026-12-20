package com.abluepoint.summer.plugin.internal;

import java.io.IOException;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.net.URLStreamHandlerFactory;
import java.util.function.Consumer;

/** JAXP reopens the schema by system ID. Expose only the running core's exact schema URL. */
final class SchemaHandler extends URLStreamHandler {
    static final String XSD = "org/apache/karaf/features/karaf-features-1.6.0.xsd";
    private static final SchemaHandler INSTANCE = new SchemaHandler();
    private static boolean registered;
    private volatile URL schema;

    static synchronized void bind(Consumer<URLStreamHandlerFactory> register, URL resource) {
        if (!registered) {
            register.accept(protocol -> "bundle".equals(protocol) ? INSTANCE : null);
            registered = true;
        }
        INSTANCE.schema = resource;
    }

    static synchronized void release(URL owner) {
        if (INSTANCE.schema == owner) INSTANCE.schema = null;
    }

    @Override protected URLConnection openConnection(URL request) throws IOException {
        var resource = schema;
        if (resource == null || !resource.toExternalForm().equals(request.toExternalForm()))
            throw new IOException("Unknown bundle resource");
        return resource.openConnection();
    }
}
