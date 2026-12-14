package com.example.server.dto;

/**
 * The <strong>raw</strong> LLM intent-classification result, used to deserialize model JSON.
 *
 * <p>{@code mode} is intentionally a string rather than the {@link AnalysisMode} enum: models may
 * return inconsistent casing, whitespace, or unknown values that fail enum deserialization. The
 * higher-level {@code ModeRouter} uses {@link AnalysisMode#fromNullable(String)} to parse leniently
 * with fallback, isolating uncontrolled model output from the public {@link RouteDecision}
 * contract.
 *
 * @param mode Model-provided mode name (expected, but not guaranteed, to be
 *     GENERAL/LEARNING/REVIEW/CREATION)
 * @param reason One-sentence model explanation, possibly empty
 */
public record ModeClassification(String mode, String reason) {}
