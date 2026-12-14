/**
 * Cross-layer contracts: a unified response envelope and error codes.
 *
 * <p>{@code Result<T>} is the response envelope for all REST endpoints (code / message / data);
 * {@code ErrorCode} defines business error codes and their corresponding HTTP statuses. Together
 * they let the frontend parse success and failure using one structure across endpoints.
 *
 * <p>This package has no business-layer dependencies and may be referenced by controllers,
 * exceptions, and services.
 */
package com.example.server.common;
