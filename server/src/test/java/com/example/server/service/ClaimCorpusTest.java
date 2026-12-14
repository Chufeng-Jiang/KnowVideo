package com.example.server.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.example.server.dto.*;
import com.example.server.service.mode.ModeRegistry;
import com.example.server.utils.AiModelClient;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class ClaimCorpusTest {
  static List<OfflineAgentEvaluationRunner.Pair> pairs() throws Exception {
    return OfflineAgentEvaluationRunner.pairs();
  }

  @Test
  void distinctTasksAcrossModes() throws Exception {
    var rows = pairs();
    assertTrue(rows.size() >= 100);
    assertEquals(rows.size(), rows.stream().map(r -> r.task().name()).distinct().count());
    assertEquals(rows.size(), rows.stream().map(r -> r.quote()).distinct().count());
    for (var mode : AnalysisMode.values())
      assertTrue(rows.stream().filter(r -> mode.name().equals(r.mode())).count() >= 25);
  }

  @ParameterizedTest
  @MethodSource("pairs")
  void separatesQuoteFromCounterfactual(OfflineAgentEvaluationRunner.Pair row) {
    var eval = new AgentEvaluationService(null, new EvidenceVerificationService());
    var task = row.task();
    assertTrue(row.quote().contains(row.keyword()));
    var profile = new ModeRegistry().of(AnalysisMode.fromRequest(task.mode()));
    var sections =
        profile.requiredSectionKeys().stream()
            .map(key -> new AnalysisResult.Section(key, key, List.of(row.quote())))
            .toList();
    var model = mock(AiModelClient.class);
    var telemetry = mock(AgentTelemetry.class);
    when(telemetry.currentUsage()).thenReturn(new AgentTelemetry.BudgetUsage(0, 0));
    when(model.plan(any(), any()))
        .thenReturn(new AgentState.AgentPlan(row.topic(), List.of(row.topic())));
    when(model.critique(any(), any(), any(), any()))
        .thenReturn(new AgentState.CriticResult(true, null, null, null, null));
    var loop =
        new AgentLoopService(
            model,
            new LongVideoContextService(telemetry, null, null, null, null),
            null,
            telemetry,
            new EvidenceVerificationService(),
            null,
            2,
            20000,
            10000,
            0);
    var correct =
        new AnalysisResult(
            row.topic(),
            List.of(row.quote()),
            List.of(new AnalysisResult.Evidence(5000, row.source(), row.quote(), row.quote())),
            List.of(),
            sections);

    for (String claim : List.of(row.quote(), row.unsupported())) {
      boolean valid = claim.equals(row.quote());
      var citation = new AnalysisResult.Evidence(5000, row.source(), row.quote(), claim);
      var result =
          new AnalysisResult("title", List.of(claim), List.of(citation), List.of(), sections);
      var state =
          new AgentState(
              "goal", null, result, new AgentState.CriticResult(true, null, null, null, null), 1);
      var metrics = eval.evaluate(task.context(), state);
      var verifier = new EvidenceVerificationService();
      assertEquals(
          verifier.assess(task.context(), claim, result, state.critique()),
          verifier.verify(task.context(), result, state.critique()).verdicts().getFirst());
      assertEquals(1d, metrics.citationMatchRate());
      assertEquals(valid ? 1d : 0d, metrics.claimEvidenceSupportRate());
      assertEquals(valid, task.matches(result));
      // A blanket positive Critic cannot certify an unsupported paraphrase.
      when(model.execute(any(), any(), any(), any())).thenReturn(result, correct);
      var outcome = loop.run(null, task.context(), profile);
      assertEquals(valid ? 1 : 2, outcome.round());
      assertTrue(outcome.critique().passed());
      assertEquals(List.of(row.quote()), outcome.result().conclusions());
      assertTrue(task.matches(outcome.result()));
      if (List.of(
                  "Project progress",
                  "Signing status",
                  "Host",
                  "Office hours",
                  "Sales",
                  "Inventory",
                  "Authorization",
                  "Budget",
                  "Shuttle direction",
                  "Voice-over",
                  "Pricing")
              .contains(row.topic())
          && !valid) assertEquals("CONTRADICTED", metrics.semanticStatus());
    }
  }

  @Test
  void rejectsClippedNegation() {
    var context =
        new VideoContext(
            "test",
            "goal",
            List.of(new VideoContext.VideoSegment(0, 1, "Does not support refunds", null, null)));
    assertFalse(
        new EvidenceVerificationService()
            .supportsClaim(
                context,
                "support refunds",
                new AnalysisResult.Evidence(0, "ASR", "support refunds", "support refunds")));
  }

  @Test
  void verifiesGroundedParaphrasesAndRejectsMissingOrAmbiguousReviews() throws Exception {
    var context =
        new VideoContext(
            "fixture",
            "goal",
            List.of(
                new VideoContext.VideoSegment(
                    0, 2000, "The budget remains unchanged", null, null)));
    var evidence =
        new AnalysisResult.Evidence(
            500, "ASR", "The budget remains unchanged", "Funding has not been adjusted");
    var result =
        new AnalysisResult("title", List.of(evidence.claim()), List.of(evidence), null, null);
    var verifier = new EvidenceVerificationService();
    var good =
        new AgentState.ClaimCheck(
            evidence.claim(), 500L, "ENTAILED", "Funding and the budget are both unchanged");
    var legacy =
        new com.fasterxml.jackson.databind.ObjectMapper()
            .readValue("{\"passed\":true}", AgentState.CriticResult.class);
    assertEquals(
        EvidenceVerificationService.Verdict.UNVERIFIED,
        verifier.assess(context, evidence.claim(), result, legacy));
    for (var checks :
        List.of(
            List.of(good),
            List.of(good, good),
            List.of(
                new AgentState.ClaimCheck(
                    evidence.claim(), 501L, "ENTAILED", "Different timestamp")),
            List.of(new AgentState.ClaimCheck(evidence.claim(), 500L, "ENTAILED", "")),
            List.of(new AgentState.ClaimCheck(evidence.claim(), 500L, "UNKNOWN", "Unclear")))) {
      var review = new AgentState.CriticResult(true, null, null, null, null, checks);
      assertEquals(
          verifier.assess(context, evidence.claim(), result, review),
          verifier.verify(context, result, review).verdicts().getFirst());
      assertEquals(
          checks.equals(List.of(good))
              ? EvidenceVerificationService.Verdict.MODEL_REVIEWED
              : EvidenceVerificationService.Verdict.UNVERIFIED,
          verifier.assess(context, evidence.claim(), result, review));
    }
  }

  @Test
  void falseModelEndorsementCannotOverrideRuleConflict() {
    var context =
        new VideoContext(
            "fixture",
            "goal",
            List.of(
                new VideoContext.VideoSegment(
                    0, 2000, "The project decided to delay the release", null, null)));
    var claim = "The project decided to release on schedule";
    var result =
        new AnalysisResult(
            "title",
            List.of(claim),
            List.of(
                new AnalysisResult.Evidence(
                    500, "ASR", "The project decided to delay the release", claim)),
            null,
            null);
    var review =
        new AgentState.CriticResult(
            true,
            null,
            null,
            null,
            null,
            List.of(
                new AgentState.ClaimCheck(claim, 500L, "ENTAILED", "Incorrect model judgment")));
    assertEquals(
        EvidenceVerificationService.Verdict.CONTRADICTED,
        new EvidenceVerificationService().assess(context, claim, result, review));
  }
}
