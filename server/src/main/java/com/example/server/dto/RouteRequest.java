package com.example.server.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Automatic intent-routing request. Put the goal in the body to keep it out of URLs, proxy logs,
 * and browser history.
 */
public record RouteRequest(
    @NotBlank(message = "Analysis goal is required")
        @Size(max = 500, message = "Analysis goal must not exceed 500 characters")
        String goal) {}
