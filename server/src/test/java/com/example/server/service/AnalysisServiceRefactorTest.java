package com.example.server.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.example.server.dto.*;
import com.example.server.service.mode.ModeRegistry;
import com.example.server.utils.AiModelClient;
import com.example.server.utils.AnalysisTaskKeys;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;

class AnalysisServiceRefactorTest {
  @Test
  void followUpKeepsModeScopedHistoryAndReleasesTraceOnSuccess() {
    var checkpoints = mock(AgentCheckpointService.class);
    var loop = mock(AgentLoopService.class);
    var telemetry = mock(AgentTelemetry.class);
    var redis = mock(StringRedisTemplate.class, RETURNS_DEEP_STUBS);
    var context = new VideoContext("source", "", List.of());
    when(checkpoints.loadContext(7L)).thenReturn(context);
    when(telemetry.start(7L, "Question", AnalysisMode.REVIEW)).thenReturn("trace");
    when(loop.executeWithinBudget(any()))
        .thenAnswer(call -> ((Supplier<?>) call.getArgument(0)).get());
    var result =
        new AgentState(
            "Question",
            null,
            new AnalysisResult("answer", List.of("claim"), List.of(), List.of(), List.of()),
            null,
            1);
    when(loop.run(isNull(), any(), any())).thenReturn(result);
    var service =
        new FollowUpService(
            checkpoints,
            loop,
            telemetry,
            mock(LongVideoContextService.class),
            new ModeRegistry(),
            redis,
            mock(AiModelClient.class),
            new ObjectMapper());
    assertTrue(service.followUp(7L, "Goal", "Question", AnalysisMode.REVIEW).contains("answer"));
    String key = "followup:history:7:" + AnalysisTaskKeys.goalDigest("Goal", AnalysisMode.REVIEW);
    verify(redis.opsForList()).range(key, 0, 9);
    verify(redis.opsForList()).rightPush(eq(key), contains("Question"));
    verify(checkpoints).loadResult(7L, "Goal", AnalysisMode.REVIEW);
    verify(telemetry).flush("trace");
    verify(telemetry).clear();
  }

  @Test
  void followUpPropagatesDeadlineAndAlwaysReleasesTrace() {
    var checkpoints = mock(AgentCheckpointService.class);
    when(checkpoints.loadContext(7L)).thenReturn(new VideoContext("source", "", List.of()));
    var loop = mock(AgentLoopService.class);
    var telemetry = mock(AgentTelemetry.class);
    when(telemetry.start(7L, "Question", AnalysisMode.GENERAL)).thenReturn("trace");
    when(loop.executeWithinBudget(any()))
        .thenThrow(new AgentExecutionBudget.DeadlineExceededException("expired"));
    var service =
        new FollowUpService(
            checkpoints,
            loop,
            telemetry,
            mock(LongVideoContextService.class),
            new ModeRegistry(),
            mock(StringRedisTemplate.class),
            mock(AiModelClient.class),
            new ObjectMapper());
    assertThrows(
        AgentExecutionBudget.DeadlineExceededException.class,
        () -> service.followUp(7L, null, "Question"));
    verify(telemetry).flush("trace");
    verify(telemetry).clear();
  }

  @Test
  void interactiveSearchReturnsSnippetsAndAlwaysReleasesTrace() {
    var checkpoints = mock(AgentCheckpointService.class);
    when(checkpoints.loadContext(7L)).thenReturn(new VideoContext("source", "", List.of()));
    var telemetry = mock(AgentTelemetry.class);
    when(telemetry.start(7L, "query")).thenReturn("trace");
    var contexts = mock(LongVideoContextService.class);
    when(contexts.searchEvidence(eq(7L), any()))
        .thenReturn(
            List.of(
                new VideoEvidenceHit(
                    10, 20, "ASR", "snippet", "full transcript", List.of("full OCR"))));
    var service = new EvidenceSearchService(checkpoints, telemetry, contexts);
    var hit = service.searchEvidence(7L, "query").getFirst();
    assertEquals("snippet", hit.snippet());
    assertEquals("", hit.transcript());
    assertTrue(hit.ocrTexts().isEmpty());
    verify(telemetry).flush("trace");
    verify(telemetry).clear();
    clearInvocations(telemetry);
    when(contexts.searchEvidence(eq(7L), any())).thenThrow(new IllegalStateException("offline"));
    assertThrows(IllegalStateException.class, () -> service.searchEvidence(7L, "query"));
    verify(telemetry).flush("trace");
    verify(telemetry).clear();
  }

  @Test
  void typedEvaluationRetainsHttpFieldsNullAcceptanceAndModeScopedFeedback() throws Exception {
    var checkpoints = mock(AgentCheckpointService.class);
    when(checkpoints.loadFeedback(7L)).thenReturn(List.of());
    var evaluation = new AgentEvaluationService(checkpoints, new EvidenceVerificationService());
    var metrics = evaluation.evaluate(7L, "Goal", AnalysisMode.REVIEW);
    var json = new ObjectMapper().valueToTree(metrics);
    Set<String> fields = new HashSet<>();
    json.fieldNames().forEachRemaining(fields::add);
    assertEquals(
        Set.of(
            "structuredValid",
            "criticStatus",
            "citationMatchRate",
            "timestampCoverageRate",
            "evidenceSupportRate",
            "modelReviewedClaims",
            "claimBindingRate",
            "claimEvidenceSupportRate",
            "contradictedClaims",
            "unverifiedClaims",
            "missingClaims",
            "semanticStatus",
            "criticPassed",
            "userAcceptanceRate",
            "ratingSamples",
            "feedbackSamples"),
        fields);
    assertTrue(json.get("userAcceptanceRate").isNull());
    assertEquals(0, json.get("ratingSamples").intValue());
    when(checkpoints.loadFeedback(7L))
        .thenReturn(List.of(feedback("REVIEW", -1), feedback("GENERAL", 1)));
    metrics = evaluation.evaluate(7L, "Goal", AnalysisMode.REVIEW);
    assertEquals(0d, metrics.userAcceptanceRate());
    assertEquals(1, metrics.feedbackSamples());
    assertEquals(1, metrics.ratingSamples());
  }

  private AgentFeedback feedback(String mode, int rating) {
    return new AgentFeedback(
        7L, "Goal", mode, rating, null, null, null, List.of(), null, null, null);
  }
}
