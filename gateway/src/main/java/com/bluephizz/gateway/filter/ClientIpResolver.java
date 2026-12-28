package com.bluephizz.gateway.filter;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;

/**
 * Resolves the client IP while only trusting X-Forwarded-For when the immediate peer matches
 * spring.cloud.gateway.server.webflux.trusted-proxies.
 */
@Component
public class ClientIpResolver {

    private final Pattern trustedProxies;

    public ClientIpResolver(
            @Value("${spring.cloud.gateway.server.webflux.trusted-proxies:}") String trustedProxiesRegex
    ) {
        if (trustedProxiesRegex == null || trustedProxiesRegex.isBlank()) {
            this.trustedProxies = null;
        } else {
            this.trustedProxies = Pattern.compile(trustedProxiesRegex);
        }
    }

    public String resolve(ServerHttpRequest request) {
        String remoteIp = extractRemoteIp(request.getRemoteAddress());
        if (trustedProxies == null || remoteIp == null || !trustedProxies.matcher(remoteIp).matches()) {
            return remoteIp != null ? remoteIp : "unknown";
        }

        List<String> xffValues = request.getHeaders().get("X-Forwarded-For");
        if (xffValues == null || xffValues.isEmpty()) {
            return remoteIp;
        }

        String joined = String.join(",", xffValues);
        String[] parts = joined.split(",");
        // Walk from rightmost hop toward leftmost and return the first non-trusted IP.
        for (int i = parts.length - 1; i >= 0; i--) {
            String candidate = parts[i].trim();
            if (!candidate.isEmpty() && !trustedProxies.matcher(candidate).matches()) {
                return candidate;
            }
        }
        return remoteIp;
    }

    private String extractRemoteIp(InetSocketAddress remoteAddress) {
        if (remoteAddress == null) {
            return null;
        }
        InetAddress addr = remoteAddress.getAddress();
        return addr != null ? addr.getHostAddress() : remoteAddress.getHostString();
    }
}
