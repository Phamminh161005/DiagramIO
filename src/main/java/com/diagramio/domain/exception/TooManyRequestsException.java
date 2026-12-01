package com.diagramio.domain.exception;

import java.time.Duration;

/** Vượt giới hạn tần suất (HTTP 429); {@code retryAfter} là thời gian client nên chờ trước khi thử lại. */
public class TooManyRequestsException extends DomainException {

    private final Duration retryAfter;

    public TooManyRequestsException(String message, Duration retryAfter) {
        super(message);
        this.retryAfter = retryAfter;
    }

    public Duration retryAfter() {
        return retryAfter;
    }
}
