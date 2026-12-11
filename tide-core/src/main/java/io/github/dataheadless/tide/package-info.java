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

/**
 * Tide core: the dependency-free kernel of the Tide rate limiter.
 *
 * <p>This package holds the primitives that run on the request's hot path — currently the
 * {@link io.github.dataheadless.tide.Gcra} kernel. Everything here is pure Java with no external
 * dependencies and no per-request allocation, so garbage collection never touches an admission decision.
 *
 * <p>See {@code docs/DESIGN.md} for the full design, including the distributed layers (gossip shares,
 * the amortized credit ledger, and the AIMD health governor) that build on this kernel.
 */
package io.github.dataheadless.tide;
