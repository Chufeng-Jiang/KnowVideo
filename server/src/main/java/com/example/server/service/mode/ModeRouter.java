package com.example.server.service.mode;

import com.example.server.dto.AnalysisMode;
import com.example.server.dto.ModeClassification;
import com.example.server.dto.RouteDecision;
import com.example.server.utils.AiModelClient;
import org.redisson.api.RRateLimiter;
import org.redisson.api.RateIntervalUnit;
import org.redisson.api.RateType;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Intent router: use the LLM to classify a natural-language analysis goal into a concrete {@link
 * AnalysisMode}.
 *
 * <h2>Design constraints</h2>
 *
 * <ol>
 *   <li><b>Never block the main flow.</b> Routing is an optional enhancement. Timeouts, empty
 *       responses, and unknown modes fall back to {@link AnalysisMode#GENERAL}. This class
 *       <em>exposes no exceptions</em>; {@link #route(String)} always returns a usable {@link
 *       RouteDecision}。
 *   <li><b>Return only concrete modes.</b> Resolve routing before submission and idempotency-key
 *       generation. Never return intermediate AUTO/pending states. The frontend uses the resolved
 *       mode to keep task keys consistent across reads and writes.
 *   <li><b>Parse leniently.</b> Model output is uncontrolled; use {@link
 *       AnalysisMode#fromNullable(String)} for case normalization and invalid-value fallback,
 *       containing uncertainty here.
 * </ol>
 */
@Service
public class ModeRouter {

  private static final Logger log = LoggerFactory.getLogger(ModeRouter.class);
  private static final int USER_ROUTES_PER_MINUTE = 10;
  private static final int GLOBAL_ROUTES_PER_MINUTE = 60;

  private final AiModelClient modelClient;
  private final RedissonClient redissonClient;

  public ModeRouter(AiModelClient modelClient, RedissonClient redissonClient) {
    this.modelClient = modelClient;
    this.redissonClient = redissonClient;
  }

  /**
   * Infer a mode from the goal. Exceptions, empty goals, and unknown results fall back to {@link
   * AnalysisMode#GENERAL}, always yielding a usable concrete mode.
   */
  public RouteDecision route(String goal) {
    if (goal == null || goal.isBlank()) {
      return new RouteDecision(
          AnalysisMode.GENERAL, "No analysis goal provided. Using General mode");
    }
    try (var deadline = com.example.server.service.AgentExecutionBudget.open(6500)) {
      ModeClassification classification = modelClient.classifyMode(goal.trim());
      AnalysisMode mode =
          AnalysisMode.fromNullable(classification == null ? null : classification.mode());
      String reason = pickReason(classification, mode);
      return new RouteDecision(mode, reason);
    } catch (Exception e) {
      // Log routing failures and fall back to General so analysis can continue.
      log.warn(
          "Automatic intent routing failed; falling back to GENERAL. goalLength={}",
          goal.length(),
          e);
      return new RouteDecision(
          AnalysisMode.GENERAL, "Intent detection is unavailable. Using General mode");
    }
  }

  /**
   * User-facing routing entry point. Routing consumes a model call, so use a separate quota. Fall
   * back to GENERAL when quota is exhausted or Redis is unavailable.
   */
  public RouteDecision route(String goal, Long userId) {
    if (!tryAcquireQuota(userId)) {
      return new RouteDecision(
          AnalysisMode.GENERAL, "Automatic routing is busy. Using General mode");
    }
    return route(goal);
  }

  private boolean tryAcquireQuota(Long userId) {
    if (userId == null) return false;
    try {
      RRateLimiter userLimiter = redissonClient.getRateLimiter("limit:ai:route:user:" + userId);
      userLimiter.trySetRate(RateType.OVERALL, USER_ROUTES_PER_MINUTE, 1, RateIntervalUnit.MINUTES);
      if (!userLimiter.tryAcquire()) return false;

      RRateLimiter globalLimiter = redissonClient.getRateLimiter("limit:ai:route:global");
      globalLimiter.trySetRate(
          RateType.OVERALL, GLOBAL_ROUTES_PER_MINUTE, 1, RateIntervalUnit.MINUTES);
      return globalLimiter.tryAcquire();
    } catch (RuntimeException e) {
      log.warn(
          "Intent-routing rate limiter unavailable; falling back to GENERAL. userId={}", userId, e);
      return false;
    }
  }

  /** Prefer the model explanation; otherwise provide a fallback for the resolved mode. */
  private String pickReason(ModeClassification classification, AnalysisMode mode) {
    if (classification != null
        && classification.reason() != null
        && !classification.reason().isBlank()) {
      return classification.reason().trim();
    }
    return switch (mode) {
      case LEARNING ->
          "This goal focuses on organizing and reviewing knowledge. Learning mode selected";
      case REVIEW ->
          "This goal focuses on finding errors and verifying claims. Review mode selected";
      case CREATION -> "This goal focuses on creating new content. Creation mode selected";
      case GENERAL -> "This is a general-purpose goal. General mode selected";
    };
  }
}
