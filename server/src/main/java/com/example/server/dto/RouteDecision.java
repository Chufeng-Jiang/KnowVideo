package com.example.server.dto;

/**
 * Public intent-routing result: the mode the AI selects for the analysis goal and a user-facing
 * explanation.
 *
 * <p>Invariant: {@link #mode} must be one of the four <strong>concrete</strong> modes
 * (GENERAL/LEARNING/REVIEW/CREATION),never an intermediate state such as pending routing / AUTO.
 * Routing must resolve to a concrete mode <em>before</em> generating any idempotency key; otherwise
 * writers (submission/consumption) and readers (status/rerun) use different keys, hiding results
 * and causing repeated computation. The frontend uses {@code mode} for every subsequent request to
 * keep read and write keys identical.
 *
 * <p>The compact constructor handles nulls so exceptional paths still produce a valid General
 * decision.
 *
 * @param mode Final concrete analysis mode
 * @param reason Brief user-facing explanation in English
 */
public record RouteDecision(AnalysisMode mode, String reason) {

  public RouteDecision {
    if (mode == null) {
      mode = AnalysisMode.GENERAL;
    }
    if (reason == null || reason.isBlank()) {
      reason = "Using General mode";
    }
  }
}
