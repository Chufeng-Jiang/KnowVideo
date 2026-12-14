package com.example.server.dto;

import java.util.Locale;

/**
 * Analysis mode: selects the Agent workflow and structured output format.
 *
 * <p>{@link #GENERAL} is the default and fallback mode, preserving the original workflow. Other
 * modes add Planner/Executor/Critic instructions and output sections. To add a mode, add an enum
 * value here and register a Profile in {@code ModeRegistry} without changing core orchestration.
 */
public enum AnalysisMode {

  /** General analysis (default): conclusions, timestamped evidence, and suggestions. */
  GENERAL,
  /** Learning mode: concept outline, key and difficult topics, self-tests, and common mistakes. */
  LEARNING,
  /** Review mode: logical gaps, overstatements, omissions, and questionable claims. */
  REVIEW,
  /** Creation mode: highlights, titles, descriptions, and narration scripts. */
  CREATION;

  /**
   * Safely parse a nullable mode string. Null or unrecognized values fall back to {@link #GENERAL},
   * so legacy messages and invalid inputs do not interrupt tasks because of the mode field.
   */
  public static AnalysisMode fromNullable(String value) {
    if (value == null || value.isBlank()) return GENERAL;
    try {
      return valueOf(value.trim().toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException e) {
      return GENERAL;
    }
  }

  /**
   * Parse a mode from an HTTP request. Missing values default to GENERAL, but explicitly invalid
   * values are rejected so a typo in REVIEW does not silently execute GENERAL.
   */
  public static AnalysisMode fromRequest(String value) {
    if (value == null || value.isBlank()) return GENERAL;
    try {
      return valueOf(value.trim().toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("Unsupported analysis mode: " + value);
    }
  }
}
