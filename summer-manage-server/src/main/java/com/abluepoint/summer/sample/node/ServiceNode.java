package com.abluepoint.summer.sample.node;

import io.netty.util.NetUtil;
import java.net.InetAddress;
import java.net.UnknownHostException;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** The local service endpoint, independent of the client and proxy headers. */
@Component
public final class ServiceNode {
    private final Environment environment;
    private final String serviceName;
    private final String podIp;
    private final String hostAddress;

    ServiceNode(Environment environment) {
        this.environment = environment;
        String name = environment.getProperty("spring.application.name", "").strip();
        if (name.isBlank() || name.codePoints().anyMatch(Character::isISOControl)) name = "summer-manage-server";
        serviceName = name.codePointCount(0, name.length()) <= 128 ? name : name.substring(0, name.offsetByCodePoints(0, 128));
        // Kubernetes Downward API: status.podIP. A sidecar may connect over loopback.
        podIp = address(environment.getProperty("POD_IP"));
        String bindAddress = address(environment.getProperty("server.address"));
        hostAddress = podIp == null && bindAddress == null ? localAddress() : bindAddress;
    }

    private static String address(String value) {
        if (value == null) return null;
        String ip = value.strip();
        if (ip.length() > 64 || ip.equals("0.0.0.0") || ip.equals("::")) return null;
        return NetUtil.isValidIpV4Address(ip) || NetUtil.isValidIpV6Address(ip) ? ip : null;
    }

    private static String localAddress() {
        try {
            return InetAddress.getLocalHost().getHostAddress();
        } catch (UnknownHostException unavailable) {
            return null;
        }
    }

    public String serviceName() { return serviceName; }

    public String serverIp() {
        if (podIp != null) return podIp;
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes context) {
            String local = address(context.getRequest().getLocalAddr());
            if (local != null) return local;
        }
        return hostAddress;
    }

    public Integer serverPort() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes context) {
            int port = context.getRequest().getLocalPort();
            if (port > 0) return port;
        }
        // Boot publishes the actual port after binding, including server.port=0.
        Integer port = environment.getProperty("local.server.port", Integer.class);
        if (port == null) port = environment.getProperty("server.port", Integer.class);
        return port != null && port > 0 ? port : null;
    }
}
