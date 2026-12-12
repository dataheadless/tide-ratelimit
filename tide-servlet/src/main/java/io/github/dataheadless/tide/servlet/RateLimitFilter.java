/*
 * Copyright 2026 The Tide Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.github.dataheadless.tide.servlet;

import io.github.dataheadless.tide.LimiterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;

/**
 * A servlet {@link jakarta.servlet.Filter} that rate-limits requests with a Tide {@link LimiterRegistry}.
 * Works in any Jakarta servlet container (Tomcat 10+, Jetty 11+) and with Spring MVC — register it as a
 * {@code FilterRegistrationBean} or a {@code @WebFilter}.
 *
 * <p>On admission the request proceeds down the chain. On rejection the filter short-circuits with
 * {@code 429 Too Many Requests} and a {@code Retry-After} header (whole seconds, rounded up) derived from the
 * limiter, and writes nothing to the chain. A {@code null} key from the resolver means "do not limit this
 * request" (for example, allow-listed health checks).
 *
 * <pre>{@code
 * LimiterRegistry<String> limits = LimiterRegistry.perSecond(100.0, 20.0).build();
 * RateLimitFilter filter = RateLimitFilter.builder(limits)
 *         .keyBy(RateLimitFilter.byClientIp())   // or byHeader("X-Api-Key")
 *         .build();
 * }</pre>
 */
public final class RateLimitFilter extends HttpFilter {

    private final transient LimiterRegistry<String> limits;
    private final transient Function<HttpServletRequest, String> keyResolver;
    private final transient ToDoubleFunction<HttpServletRequest> costFunction;
    private final int rejectStatus;
    private final boolean sendRetryAfter;

    private RateLimitFilter(Builder b) {
        this.limits = b.limits;
        this.keyResolver = b.keyResolver;
        this.costFunction = b.costFunction;
        this.rejectStatus = b.rejectStatus;
        this.sendRetryAfter = b.sendRetryAfter;
    }

    @Override
    protected void doFilter(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        String key = keyResolver.apply(request);
        if (key == null) {
            chain.doFilter(request, response); // unlimited (e.g. allow-listed)
            return;
        }
        double cost = costFunction.applyAsDouble(request);
        long now = System.nanoTime();
        if (limits.allowAt(key, cost, now)) {
            chain.doFilter(request, response);
            return;
        }
        if (sendRetryAfter) {
            long waitNanos = limits.retryAfterNanos(key, now);
            long seconds = Math.max(1L, (waitNanos + 999_999_999L) / 1_000_000_000L); // ceil, at least 1s
            response.setHeader("Retry-After", Long.toString(seconds));
        }
        response.sendError(rejectStatus, "Rate limit exceeded");
    }

    /** Resolves the limiter key from the client IP ({@code getRemoteAddr}). */
    public static Function<HttpServletRequest, String> byClientIp() {
        return HttpServletRequest::getRemoteAddr;
    }

    /** Resolves the limiter key from a request header (e.g. {@code X-Api-Key}); null if the header is absent. */
    public static Function<HttpServletRequest, String> byHeader(String headerName) {
        Objects.requireNonNull(headerName, "headerName");
        return req -> req.getHeader(headerName);
    }

    /** Starts a builder wrapping the given registry. */
    public static Builder builder(LimiterRegistry<String> limits) {
        return new Builder(limits);
    }

    /** Fluent configuration for {@link RateLimitFilter}. */
    public static final class Builder {
        private final LimiterRegistry<String> limits;
        private Function<HttpServletRequest, String> keyResolver = byClientIp();
        private ToDoubleFunction<HttpServletRequest> costFunction = req -> 1.0;
        private int rejectStatus = 429; // HttpServletResponse has no SC_TOO_MANY_REQUESTS constant
        private boolean sendRetryAfter = true;

        private Builder(LimiterRegistry<String> limits) {
            this.limits = Objects.requireNonNull(limits, "limits");
        }

        /** How to derive the limiter key from a request; returning null skips limiting that request. */
        public Builder keyBy(Function<HttpServletRequest, String> keyResolver) {
            this.keyResolver = Objects.requireNonNull(keyResolver, "keyResolver");
            return this;
        }

        /** How many cost units a request charges (default 1.0). */
        public Builder costBy(ToDoubleFunction<HttpServletRequest> costFunction) {
            this.costFunction = Objects.requireNonNull(costFunction, "costFunction");
            return this;
        }

        /** The HTTP status sent on rejection (default 429). */
        public Builder rejectStatus(int rejectStatus) {
            this.rejectStatus = rejectStatus;
            return this;
        }

        /** Whether to send a {@code Retry-After} header on rejection (default true). */
        public Builder sendRetryAfter(boolean sendRetryAfter) {
            this.sendRetryAfter = sendRetryAfter;
            return this;
        }

        public RateLimitFilter build() {
            return new RateLimitFilter(this);
        }
    }
}
