package com.bluephizz.gateway.filter;

import com.bluephizz.common.ApiKeyEntry;
import com.bluephizz.common.ApiKeyHasher;
import com.bluephizz.common.PolicyRule;
import com.bluephizz.common.TenantSnapshot;
import com.bluephizz.gateway.config.GatewayProperties;
import com.bluephizz.gateway.limiter.RateLimitDecision;
import com.bluephizz.gateway.limiter.RateLimitRule;
import com.bluephizz.gateway.limiter.RateLimiter;
import com.bluephizz.gateway.limiter.RateLimiterUnavailableException;
import com.bluephizz.gateway.metrics.RateLimiterMetrics;
import com.bluephizz.gateway.policy.PolicyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@Component
public class RateLimitGlobalFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(RateLimitGlobalFilter.class);

    public static final String HEADER_API_KEY = "X-API-Key";
    public static final String HEADER_TENANT_ID = "X-Tenant-Id";
    public static final String HEADER_LIMIT = "X-RateLimit-Limit";
    public static final String HEADER_REMAINING = "X-RateLimit-Remaining";
    public static final String HEADER_RESET = "X-RateLimit-Reset";
    public static final String HEADER_STATUS = "X-RateLimit-Status";

    private final GatewayProperties properties;
    private final PolicyStore policyStore;
    private final RateLimiter rateLimiter;
    private final ClientIpResolver clientIpResolver;
    private final ProblemResponseWriter problemWriter;
    private final RateLimiterMetrics metrics;

    public RateLimitGlobalFilter(
            GatewayProperties properties,
            PolicyStore policyStore,
            RateLimiter rateLimiter,
            ClientIpResolver clientIpResolver,
            ProblemResponseWriter problemWriter,
            RateLimiterMetrics metrics
    ) {
        this.properties = properties;
        this.policyStore = policyStore;
        this.rateLimiter = rateLimiter;
        this.clientIpResolver = clientIpResolver;
        this.problemWriter = problemWriter;
        this.metrics = metrics;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String rawApiKey = exchange.getRequest().getHeaders().getFirst(HEADER_API_KEY);
        String clientIp = clientIpResolver.resolve(exchange.getRequest());

        if (rawApiKey == null || rawApiKey.isBlank()) {
            return enforcePreAuthThen(exchange, clientIp,
                    () -> writeUnauthorized(exchange, "Missing API key"));
        }

        String keyHash = ApiKeyHasher.sha256Hex(rawApiKey);
        if (policyStore.isValidKeyCached(keyHash)) {
            return authenticateAndLimit(exchange, chain, keyHash, clientIp, false);
        }

        return enforcePreAuthThen(exchange, clientIp,
                () -> authenticateAndLimit(exchange, chain, keyHash, clientIp,
                        "degraded".equals(exchange.getResponse().getHeaders().getFirst(HEADER_STATUS))));
    }

    private Mono<Void> enforcePreAuthThen(
            ServerWebExchange exchange,
            String clientIp,
            java.util.function.Supplier<Mono<Void>> next
    ) {
        GatewayProperties.StaticRuleConfig preAuth = properties.getPreAuthIpLimit();
        if (preAuth == null || !preAuth.isEnabled()) {
            return next.get();
        }
        RateLimitRule ipRule = buildStaticRule("rl:ip:" + clientIp, preAuth);
        String algLabel = preAuth.getAlgorithm().name();
        return rateLimiter.check(List.of(ipRule))
                .flatMap(decision -> {
                    if (!decision.allowed()) {
                        metrics.recordDecision("denied", "pre-auth", algLabel);
                        return writeTooManyRequests(exchange, decision);
                    }
                    if (decision.degraded()) {
                        metrics.recordDecision("degraded", "pre-auth", algLabel);
                        exchange.getResponse().getHeaders().set(HEADER_STATUS, "degraded");
                    } else {
                        metrics.recordDecision("allowed", "pre-auth", algLabel);
                    }
                    return next.get();
                })
                .onErrorResume(RateLimiterUnavailableException.class, ex -> {
                    metrics.recordDecision("error", "pre-auth", algLabel);
                    return writeServiceUnavailable(exchange, "Rate limiter unavailable");
                });
    }

    private Mono<Void> authenticateAndLimit(
            ServerWebExchange exchange,
            GatewayFilterChain chain,
            String keyHash,
            String clientIp,
            boolean alreadyDegraded
    ) {
        return policyStore.lookupApiKey(keyHash)
                .onErrorResume(ex -> {
                    log.warn("API key lookup failed while verifying uncached key: {}", ex.toString());
                    return Mono.error(new RateLimiterUnavailableException("Identity store unavailable", ex));
                })
                .flatMap(optKey -> {
                    if (optKey.isEmpty() || !optKey.get().enabled()) {
                        return writeUnauthorized(exchange, "Invalid or disabled API key");
                    }
                    ApiKeyEntry apiKey = optKey.get();
                    return policyStore.lookupTenant(apiKey.tenantId())
                            .onErrorResume(ex -> {
                                log.warn("Tenant lookup failed for tenant={}: {}", apiKey.tenantId(), ex.toString());
                                return Mono.error(new RateLimiterUnavailableException("Policy store unavailable", ex));
                            })
                            .flatMap(optTenant -> {
                                if (optTenant.isEmpty() || !optTenant.get().enabled()) {
                                    return writeUnauthorized(exchange, "Tenant is disabled or unknown");
                                }
                                return applyTenantLimits(exchange, chain, optTenant.get(), clientIp, alreadyDegraded);
                            });
                })
                .onErrorResume(RateLimiterUnavailableException.class,
                        ex -> writeServiceUnavailable(exchange, ex.getMessage()));
    }

    private Mono<Void> applyTenantLimits(
            ServerWebExchange exchange,
            GatewayFilterChain chain,
            TenantSnapshot tenant,
            String clientIp,
            boolean alreadyDegraded
    ) {
        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        String routeId = route != null ? route.getId() : null;

        List<RateLimitRule> applicable = new ArrayList<>();
        GatewayProperties.StaticRuleConfig authIp = properties.getAuthenticatedIpLimit();
        if (authIp != null && authIp.isEnabled()) {
            applicable.add(buildStaticRule("rl:" + tenant.tenantId() + ":ip:" + clientIp, authIp));
        }

        for (PolicyRule policy : tenant.policies()) {
            if (!policy.enabled()) {
                continue;
            }
            if (policy.routeId() == null || policy.routeId().equals(routeId)) {
                applicable.add(RateLimitRule.fromPolicy(policy, properties.getDefaultFailureMode()));
            }
        }

        ServerHttpRequest sanitizedRequest = exchange.getRequest().mutate()
                .headers(headers -> {
                    headers.remove(HEADER_API_KEY);
                    headers.remove(HEADER_TENANT_ID);
                    headers.set(HEADER_TENANT_ID, tenant.tenantId());
                })
                .build();
        ServerWebExchange sanitizedExchange = exchange.mutate().request(sanitizedRequest).build();

        if (applicable.isEmpty()) {
            if (alreadyDegraded) {
                sanitizedExchange.getResponse().getHeaders().set(HEADER_STATUS, "degraded");
            }
            return chain.filter(sanitizedExchange);
        }

        return rateLimiter.check(applicable)
                .flatMap(decision -> {
                    String algLabel = primaryAlgorithm(applicable);
                    String routeLabel = routeId != null ? routeId : "unknown";
                    if (!decision.allowed()) {
                        metrics.recordDecision("denied", routeLabel, algLabel);
                        return writeTooManyRequests(sanitizedExchange, decision);
                    }
                    HttpHeaders respHeaders = sanitizedExchange.getResponse().getHeaders();
                    if (decision.degraded() || alreadyDegraded) {
                        metrics.recordDecision("degraded", routeLabel, algLabel);
                        respHeaders.set(HEADER_STATUS, "degraded");
                    } else {
                        metrics.recordDecision("allowed", routeLabel, algLabel);
                        if (decision.limit() > 0) {
                            respHeaders.set(HEADER_LIMIT, String.valueOf(decision.limit()));
                            respHeaders.set(HEADER_REMAINING, String.valueOf(decision.remaining()));
                            respHeaders.set(HEADER_RESET, String.valueOf(decision.resetSeconds()));
                        }
                    }
                    return chain.filter(sanitizedExchange);
                });
    }

    private String primaryAlgorithm(List<RateLimitRule> rules) {
        if (rules.size() == 1) {
            return rules.get(0).algorithm().name();
        }
        return "COMBINED";
    }

    private RateLimitRule buildStaticRule(String key, GatewayProperties.StaticRuleConfig cfg) {
        return new RateLimitRule(
                key,
                cfg.getAlgorithm(),
                cfg.getCapacity(),
                cfg.getRefillPerSecond(),
                cfg.getWindowMs(),
                cfg.getLimitCount(),
                cfg.getFailureMode() != null ? cfg.getFailureMode() : properties.getDefaultFailureMode()
        );
    }

    private Mono<Void> writeUnauthorized(ServerWebExchange exchange, String detail) {
        return problemWriter.write(
                exchange,
                HttpStatus.UNAUTHORIZED,
                "about:blank",
                "Unauthorized",
                detail
        );
    }

    private Mono<Void> writeTooManyRequests(ServerWebExchange exchange, RateLimitDecision decision) {
        HttpHeaders headers = exchange.getResponse().getHeaders();
        headers.set(HEADER_LIMIT, String.valueOf(decision.limit()));
        headers.set(HEADER_REMAINING, String.valueOf(decision.remaining()));
        headers.set(HEADER_RESET, String.valueOf(decision.resetSeconds()));
        headers.set(HttpHeaders.RETRY_AFTER, String.valueOf(decision.retryAfterSeconds()));
        return problemWriter.write(
                exchange,
                HttpStatus.TOO_MANY_REQUESTS,
                "about:blank",
                "Too Many Requests",
                "Rate limit exceeded"
        );
    }

    private Mono<Void> writeServiceUnavailable(ServerWebExchange exchange, String detail) {
        exchange.getResponse().getHeaders().set(
                HttpHeaders.RETRY_AFTER,
                String.valueOf(properties.getRedisUnavailableRetryAfterSeconds()));
        return problemWriter.write(
                exchange,
                HttpStatus.SERVICE_UNAVAILABLE,
                "about:blank",
                "Service Unavailable",
                detail
        );
    }

    @Override
    public int getOrder() {
        return -10;
    }
}
