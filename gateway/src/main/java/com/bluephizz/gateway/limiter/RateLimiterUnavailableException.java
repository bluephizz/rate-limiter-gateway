package com.bluephizz.gateway.limiter;

public class RateLimiterUnavailableException extends RuntimeException {

    public RateLimiterUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }

    public RateLimiterUnavailableException(String message) {
        super(message);
    }
}
