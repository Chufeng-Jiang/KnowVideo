/**
 * Domain exceptions.
 *
 * <p>{@code BusinessException} carries {@link com.example.server.common.ErrorCode} and a safe
 * user-facing message; {@code ApiExceptionHandler} converts it to a {@code Result} with a business
 * code and appropriate HTTP status, avoiding repeated manual calls to {@code
 * ResponseEntity.status(...).body(...)}。
 *
 * <p>Convention: expected failures (duplicates, rate limits, unauthorized access, missing
 * resources) throw {@code BusinessException}; unexpected exceptions go to the global fallback,
 * which logs details without exposing them.
 */
package com.example.server.exception;
