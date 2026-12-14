package com.example.server.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Shared request body for sign-in and registration.
 *
 * <p>Use validation groups: registration requires passwords of at least 8 characters, while sign-in
 * checks only presence and maximum length. Legacy short-password accounts can still sign in; {@code
 * AuthService.login} migrates their hashes after successful verification. Applying registration
 * strength rules to sign-in would lock those accounts out.
 */
public record AuthRequest(
    @NotBlank(
            message = "Username is required",
            groups = {Login.class, Register.class})
        @Size(
            min = 3,
            max = 32,
            message = "Username must contain 3-32 characters",
            groups = Register.class)
        @Size(max = 32, message = "Username must not exceed 32 characters", groups = Login.class)
        String username,
    @NotBlank(
            message = "Password is required",
            groups = {Login.class, Register.class})
        @Size(
            max = 128,
            message = "Password must not exceed 128 characters",
            groups = {Login.class, Register.class})
        @Size(
            min = 8,
            message = "Password must contain at least 8 characters",
            groups = Register.class)
        String password,
    @Size(max = 50, message = "Display name must not exceed 50 characters", groups = Register.class)
        String nickname) {
  /** Sign-in validation: check presence and maximum length without strength requirements. */
  public interface Login {}

  /** Registration validation: enforce username format and password strength. */
  public interface Register {}
}
