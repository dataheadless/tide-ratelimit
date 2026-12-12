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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.dataheadless.tide.LimiterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Drives the filter with lightweight dynamic-proxy request/response doubles — enough to exercise the 429 and
 * Retry-After wiring without standing up a servlet container.
 */
class RateLimitFilterTest {

    /** Records what the filter did to the response. */
    private static final class ResponseState {
        int status = 200;
        final Map<String, String> headers = new HashMap<>();
    }

    private static HttpServletRequest request(String ip, Map<String, String> headers) {
        return (HttpServletRequest) Proxy.newProxyInstance(
                RateLimitFilterTest.class.getClassLoader(),
                new Class<?>[] {HttpServletRequest.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getRemoteAddr" -> ip;
                    case "getHeader" -> headers.get((String) args[0]);
                    case "toString" -> "req";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> null;
                });
    }

    private static HttpServletResponse response(ResponseState state) {
        return (HttpServletResponse) Proxy.newProxyInstance(
                RateLimitFilterTest.class.getClassLoader(),
                new Class<?>[] {HttpServletResponse.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "setHeader" -> state.headers.put((String) args[0], (String) args[1]);
                        case "sendError" -> state.status = (int) args[0];
                        case "setStatus" -> state.status = (int) args[0];
                        case "getStatus" -> {
                            return state.status;
                        }
                        case "hashCode" -> {
                            return System.identityHashCode(proxy);
                        }
                        case "equals" -> {
                            return proxy == args[0];
                        }
                        default -> {
                            // no-op for everything else the filter doesn't touch
                        }
                    }
                    return null;
                });
    }

    /** A chain that just records whether it was invoked (i.e. the request was admitted). */
    private static final class RecordingChain implements FilterChain {
        boolean invoked = false;

        @Override
        public void doFilter(ServletRequest req, ServletResponse res) {
            invoked = true;
        }
    }

    @Test
    @DisplayName("admits within budget and passes the request down the chain")
    void admitsWithinBudget() throws Exception {
        LimiterRegistry<String> limits = LimiterRegistry.<String>perSecond(100.0, 20.0).build();
        RateLimitFilter filter = RateLimitFilter.builder(limits).keyBy(RateLimitFilter.byClientIp()).build();

        ResponseState state = new ResponseState();
        RecordingChain chain = new RecordingChain();
        filter.doFilter((ServletRequest) request("1.2.3.4", Map.of()),
                (ServletResponse) response(state), chain);

        assertTrue(chain.invoked, "an admitted request should proceed down the chain");
        assertEquals(200, state.status);
    }

    @Test
    @DisplayName("rejects over-budget requests with 429 and a Retry-After header, short-circuiting the chain")
    void rejectsOverBudget() throws Exception {
        LimiterRegistry<String> limits = LimiterRegistry.<String>perSecond(10.0, 5.0).build();
        RateLimitFilter filter = RateLimitFilter.builder(limits).keyBy(RateLimitFilter.byClientIp()).build();

        // Spend the burst for one IP (burst + 1 admitted at one instant), then the next is rejected.
        for (int i = 0; i < 6; i++) {
            filter.doFilter((ServletRequest) request("9.9.9.9", Map.of()),
                    (ServletResponse) response(new ResponseState()), new RecordingChain());
        }
        ResponseState state = new ResponseState();
        RecordingChain chain = new RecordingChain();
        filter.doFilter((ServletRequest) request("9.9.9.9", Map.of()), (ServletResponse) response(state), chain);

        assertFalse(chain.invoked, "a rejected request must not reach the chain");
        assertEquals(429, state.status);
        assertTrue(state.headers.containsKey("Retry-After"), "a Retry-After header should be set");
        assertTrue(Integer.parseInt(state.headers.get("Retry-After")) >= 1);
    }

    @Test
    @DisplayName("a null key (e.g. allow-listed) is never limited")
    void nullKeyIsUnlimited() throws Exception {
        LimiterRegistry<String> limits = LimiterRegistry.<String>perSecond(1.0, 1.0).build();
        RateLimitFilter filter = RateLimitFilter.builder(limits).keyBy(req -> null).build();

        for (int i = 0; i < 100; i++) {
            ResponseState state = new ResponseState();
            RecordingChain chain = new RecordingChain();
            filter.doFilter((ServletRequest) request("1.1.1.1", Map.of()),
                    (ServletResponse) response(state), chain);
            assertTrue(chain.invoked, "unlimited requests always pass");
            assertEquals(200, state.status);
        }
    }
}
