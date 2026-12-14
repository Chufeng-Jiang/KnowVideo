package com.example.server.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.server.dto.AnalysisResult;
import com.example.server.dto.VideoContext;
import java.util.List;
import org.junit.jupiter.api.Test;

class EvidenceVerificationServiceTest {

  private final EvidenceVerificationService service = new EvidenceVerificationService();

  @Test
  void rejectsUnknownSourcesEvenWhenTheyContainAValidSourceName() {
    for (String source : List.of("NOT_ASR", "OCR_GUESS", "ASR+WEB", "UNKNOWN_ASR_OCR")) {
      assertFalse(
          service.supported(
              context,
              new AnalysisResult.Evidence(125_000, source, "Preorder traversal", "Traversal")),
          source);
    }
  }

  @Test
  void acceptsOnlyDeclaredSourcesAndHonorsExclusiveSegmentEnd() {
    for (String source : List.of("ASR", "OCR", "ASR+OCR", "asr")) {
      assertTrue(
          service.supported(
              context,
              new AnalysisResult.Evidence(120_000, source, "Preorder traversal", "Traversal")),
          source);
      assertFalse(
          service.supported(
              context,
              new AnalysisResult.Evidence(180_000, source, "Preorder traversal", "Traversal")),
          source);
    }
  }

  private final VideoContext context =
      new VideoContext(
          "lesson.mp4",
          "Summarize the course",
          List.of(
              new VideoContext.VideoSegment(
                  120_000,
                  180_000,
                  "Next, we explain binary-tree preorder traversal",
                  List.of("Preorder traversal: root, left subtree, right subtree"),
                  List.of("frame_000125.jpg"))));

  @Test
  void acceptsVerbatimEvidenceAtTheDeclaredTimestamp() {
    AnalysisResult.Evidence evidence =
        new AnalysisResult.Evidence(
            125_000, "OCR", "root, left subtree, right subtree", "Preorder traversal order");

    assertTrue(service.supported(context, evidence));
    assertTrue(service.supportsClaim(context, "Preorder traversal order", evidence));
  }

  @Test
  void rejectsTextThatOnlyLooksSimilarToTheSource() {
    AnalysisResult.Evidence evidence =
        new AnalysisResult.Evidence(
            125_000, "OCR", "The root has no left subtree, so skip it", "Preorder traversal order");

    assertFalse(service.supported(context, evidence));
  }

  private VideoContext sample(String text, String source) {
    return new VideoContext(
        "test.mp4",
        "Verify claims",
        List.of(
            new VideoContext.VideoSegment(
                0,
                1000,
                source.equals("ASR") ? text : "",
                source.equals("OCR") ? List.of(text) : List.of(),
                List.of())));
  }

  @Test
  void rejectsClippedEnglishNegationForSpeechAndVisualEvidence() {
    for (String source : List.of("ASR", "OCR")) {
      for (String text :
          List.of(
              "We don't support refunds",
              "We don’t support refunds",
              "We do not support refunds",
              "We cannot support refunds",
              "We never support refunds")) {
        var evidence =
            new AnalysisResult.Evidence(500, source, "support refunds", "support refunds");
        assertEquals(
            EvidenceVerificationService.Verdict.CONTRADICTED,
            service.check(sample(text, source), evidence.claim(), evidence),
            text);
      }
    }
  }

  @Test
  void rejectsSubwordsAndRemovedWordBoundaries() {
    for (String source : List.of("ASR", "OCR")) {
      var evidence = new AnalysisResult.Evidence(500, source, "available", "available");
      assertFalse(service.supported(sample("The refund is unavailable", source), evidence));
      assertFalse(service.supported(sample("The refund is avail able", source), evidence));
      assertEquals(
          EvidenceVerificationService.Verdict.DIRECT,
          service.check(sample("The refund is AVAILABLE!", source), "available", evidence));
    }
  }

  @Test
  void preservesCompleteNegativeQuotesAndWhitespaceTolerance() {
    var text = "We don't support refunds";
    var evidence = new AnalysisResult.Evidence(500, "ASR", text, text);
    assertEquals(
        EvidenceVerificationService.Verdict.DIRECT,
        service.check(sample(text, "ASR"), text, evidence));
    var spaced = new AnalysisResult.Evidence(500, "ASR", "support  refunds", "support refunds");
    assertEquals(
        EvidenceVerificationService.Verdict.DIRECT,
        service.check(sample("We support refunds.", "ASR"), spaced.claim(), spaced));
  }

  @Test
  void batchVerificationMatchesIndividualChecksWithoutRecheckingDuplicateQuotes() {
    var verifier = org.mockito.Mockito.spy(new EvidenceVerificationService());
    var context = sample("We support refunds", "ASR");
    var evidence = new AnalysisResult.Evidence(500, "ASR", "support refunds", "support refunds");
    var result =
        new AnalysisResult(
            "test",
            List.of("support refunds", "unrelated"),
            List.of(evidence, evidence),
            List.of(),
            List.of());
    var batch = verifier.verify(context, result, null);
    assertEquals(1, batch.citationMatchRate());
    assertEquals(1, batch.timestampCoverageRate());
    assertEquals(
        List.of(
            EvidenceVerificationService.Verdict.DIRECT,
            EvidenceVerificationService.Verdict.MISSING),
        batch.verdicts());
    org.mockito.Mockito.verify(verifier, org.mockito.Mockito.times(1)).supported(context, evidence);
    org.mockito.Mockito.verify(verifier, org.mockito.Mockito.times(1))
        .timestampCovered(context, evidence);
    var changed = sample("Refunds are unavailable", "ASR");
    assertEquals(0, verifier.verify(changed, result, null).citationMatchRate());
  }
}
