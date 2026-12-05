package com.abluepoint.summer.sample.identity;

import java.util.Locale;

/** Browser-reported device details. These values are only used for display. */
record SessionDevice(String browser, String operatingSystem) {
    static SessionDevice describe(String userAgent) {
        if (userAgent == null || userAgent.isBlank()) return null;
        String agent = userAgent.toLowerCase(Locale.ROOT);
        String os = operatingSystem(agent);
        String browser = browser(agent);
        return os == null && browser == null ? null : new SessionDevice(browser, os);
    }

    private static String operatingSystem(String agent) {
        if (agent.contains("android")) return "Android";
        if (agent.contains("ipad")) return "iPadOS";
        if (agent.contains("iphone") || agent.contains("ipod")) return "iOS";
        if (agent.contains("windows")) return "Windows";
        if (agent.contains("cros")) return "ChromeOS";
        if (agent.contains("macintosh") || agent.contains("mac os")) return "macOS";
        if (agent.contains("linux")) return "Linux";
        return null;
    }

    private static String browser(String agent) {
        if (agent.contains("edg/") || agent.contains("edga/") || agent.contains("edgios/")) return "Edge";
        if (agent.contains("opr/") || agent.contains("opera")) return "Opera";
        if (agent.contains("samsungbrowser/")) return "Samsung Internet";
        if (agent.contains("firefox/") || agent.contains("fxios/")) return "Firefox";
        if (agent.contains("chromium/")) return "Chromium";
        if (agent.contains("chrome/") || agent.contains("crios/")) return "Chrome";
        if (agent.contains("safari/")) return "Safari";
        return null;
    }
}
