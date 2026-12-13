package com.abluepoint.summer.sample.node;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import static org.assertj.core.api.Assertions.assertThat;

class ServiceNodeTest {
    @Test
    void ipv6PodAndDynamicallyAssignedPortAreAvailableOutsideHttp() {
        var env = new MockEnvironment().withProperty("POD_IP", "fd00:10:42::17")
                .withProperty("server.port", "0").withProperty("server.address", "127.0.0.1");
        var node = new ServiceNode(env);
        assertThat(node.serverIp()).isEqualTo("fd00:10:42::17");
        assertThat(node.serverPort()).isNull();
        env.setProperty("local.server.port", "17980");
        assertThat(node.serverPort()).isEqualTo(17980);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "not-a-pod-ip", "0.0.0.0", "::", "10.0.0.1:8080"})
    void withoutUsablePodIpPreferLocalSocketThenServerBinding(String podIp) {
        var node = new ServiceNode(new MockEnvironment().withProperty("POD_IP", podIp)
                .withProperty("server.address", "192.0.2.10").withProperty("server.port", "8000"));
        var request = new MockHttpServletRequest();
        request.setLocalAddr("192.0.2.11");
        request.setLocalPort(8700);
        request.addHeader("X-Forwarded-For", "198.51.100.1");
        request.addHeader("X-Forwarded-Port", "443");
        var previous = RequestContextHolder.getRequestAttributes();
        try {
            RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
            assertThat(node.serverIp()).isEqualTo("192.0.2.11");
            assertThat(node.serverPort()).isEqualTo(8700);
        } finally {
            RequestContextHolder.setRequestAttributes(previous);
        }
        assertThat(node.serverIp()).isEqualTo("192.0.2.10");
        assertThat(node.serverPort()).isEqualTo(8000);
    }
}
