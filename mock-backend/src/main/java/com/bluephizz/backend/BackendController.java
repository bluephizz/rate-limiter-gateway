package com.bluephizz.backend;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

@RestController
@RequestMapping("/api/v1")
public class BackendController {

    private final AtomicLong latencyMs;

    public BackendController(@Value("${backend.latency-ms:0}") long latencyMs) {
        this.latencyMs = new AtomicLong(Math.max(0L, latencyMs));
    }

    @GetMapping({"/orders", "/orders/{id}"})
    public Mono<Map<String, Object>> orders(ServerHttpRequest request) {
        return respond("orders", request);
    }

    @GetMapping({"/search", "/search/{id}"})
    public Mono<Map<String, Object>> search(ServerHttpRequest request) {
        return respond("search", request);
    }

    private Mono<Map<String, Object>> respond(String route, ServerHttpRequest request) {
        long delay = latencyMs.get();
        Map<String, Object> body = Map.of(
                "route", route,
                "path", request.getPath().value(),
                "tenantId", request.getHeaders().getFirst("X-Tenant-Id") == null ? "" : request.getHeaders().getFirst("X-Tenant-Id"),
                "hasApiKeyHeader", request.getHeaders().containsKey("X-API-Key"),
                "timestamp", Instant.now().toString()
        );
        if (delay > 0) {
            return Mono.delay(Duration.ofMillis(delay)).thenReturn(body);
        }
        return Mono.just(body);
    }
}
