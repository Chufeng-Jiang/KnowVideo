package com.example.server.dto;

/**
 * Payload returned to the frontend after successful authentication.
 *
 * <p>Compared with the legacy {@link AuthResponse} this omits code/msg (already provided by the
 * unified {@code Result} envelope) and retains only business data: user information and the session
 * token.
 */
public record AuthData(AuthResponse.UserInfo userInfo, String token) {}
