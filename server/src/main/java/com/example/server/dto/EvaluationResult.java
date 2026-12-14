package com.example.server.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/** Typed evaluation metrics. Component names are the existing HTTP response fields. */
public record EvaluationResult(
    boolean structuredValid,
    String criticStatus,
    double citationMatchRate,
    double timestampCoverageRate,
    double evidenceSupportRate,
    int modelReviewedClaims,
    double claimBindingRate,
    double claimEvidenceSupportRate,
    int contradictedClaims,
    int unverifiedClaims,
    int missingClaims,
    String semanticStatus,
    boolean criticPassed,
    Double userAcceptanceRate,
    @JsonInclude(JsonInclude.Include.NON_NULL) Integer ratingSamples,
    @JsonInclude(JsonInclude.Include.NON_NULL) Integer feedbackSamples) {
  public EvaluationResult withFeedback(
      boolean valid, Double acceptance, int ratings, int feedback) {
    return new EvaluationResult(
        valid,
        criticStatus,
        citationMatchRate,
        timestampCoverageRate,
        evidenceSupportRate,
        modelReviewedClaims,
        claimBindingRate,
        claimEvidenceSupportRate,
        contradictedClaims,
        unverifiedClaims,
        missingClaims,
        semanticStatus,
        criticPassed,
        acceptance,
        ratings,
        feedback);
  }
}
