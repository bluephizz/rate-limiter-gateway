package com.bluephizz.gateway.filter;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetSocketAddress;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;

class ClientIpResolverTest {

    private final ClientIpResolver resolver = new ClientIpResolver("127\\.0\\.0\\.1|10\\..*");

    @Test
    void untrustedRemoteCannotSpoofXForwardedFor() {
        MockServerHttpRequest request = MockServerHttpRequest.get("/api/v1/orders")
                .remoteAddress(new InetSocketAddress("198.51.100.10", 12345))
                .header("X-Forwarded-For", "203.0.113.99")
                .build();

        assertThat(resolver.resolve(request)).isEqualTo("198.51.100.10");
    }

    @Test
    void trustedProxyUsesRightmostUntrustedIp() {
        MockServerHttpRequest request = MockServerHttpRequest.get("/api/v1/orders")
                .remoteAddress(new InetSocketAddress("10.0.0.5", 12345))
                .header("X-Forwarded-For", "1.2.3.4, 203.0.113.42, 10.0.0.2")
                .build();

        assertThat(resolver.resolve(request)).isEqualTo("203.0.113.42");
    }

    @Test
    void trustedProxyWithoutXffFallsBackToRemote() {
        MockServerHttpRequest request = MockServerHttpRequest.get("/api/v1/orders")
                .remoteAddress(new InetSocketAddress("127.0.0.1", 12345))
                .build();

        assertThat(resolver.resolve(request)).isEqualTo("127.0.0.1");
    }
}
