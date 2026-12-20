package com.abluepoint.summer.plugin.spi;

/** Register one service per operation with the summer.endpoint.id property. */
public interface PluginEndpoint {
    /** Side-effect-free check of this implementation and its required services. */
    void verify();

    PluginResult invoke(PluginRequest request, PluginAccess access);
}
