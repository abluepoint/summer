package com.abluepoint.summer.plugin.spi;

/** Request a host transfer for the current authorized route. Never accepts a tenant, repository, key or bytes. */
public record PluginFileRequest(String action, String id, String reference) {
    public static PluginFileRequest upload(String id) { return new PluginFileRequest("UPLOAD",id,null); }
    public static PluginFileRequest link(String id, String ref) { return new PluginFileRequest("LINK",id,ref); }
    public static PluginFileRequest list(String id) { return new PluginFileRequest("LIST",id,null); }
    public static PluginFileRequest download(String id, String ref) { return new PluginFileRequest("DOWNLOAD",id,ref); }
    public static PluginFileRequest delete(String id, String ref) { return new PluginFileRequest("DELETE",id,ref); }
}
