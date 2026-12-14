package com.example.server.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.example.server.dto.*;
import com.example.server.utils.*;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReviewRegressionTest {
  @Test
  void citationsPreserveNumbersDirectionSourcesAndFrameBoundaries() {
    var ver = new EvidenceVerificationService();
    var seg =
        new VideoContext.VideoSegment(
            0,
            60000,
            "Sales decreased by 1.5%, loss of -50 yuan",
            List.of("Slide chapter one", "Key points"),
            List.of());
    var ctx = new VideoContext("test", "goal", List.of(seg));
    var e =
        new AnalysisResult.Evidence(
            500, "ASR", "Sales decreased by 1.5%", "Sales increased by 25%");
    assertTrue(ver.supported(ctx, e));
    assertFalse(ver.supportsClaim(ctx, e.claim(), e));
    assertFalse(
        ver.supported(
            ctx, new AnalysisResult.Evidence(500, "ASR", "decreased by 15% loss of 50 yuan", "x")));
    assertFalse(ver.supported(ctx, new AnalysisResult.Evidence(500, "ASR", "50 yuan", "x")));
    assertFalse(
        ver.supported(ctx, new AnalysisResult.Evidence(500, "ASR+OCR", "Sales decreased", "x")));
    assertTrue(
        ver.supported(
            ctx,
            new AnalysisResult.Evidence(500, "ASR+OCR", "Sales decreased / chapter one", "x")));
    assertFalse(
        ver.supported(ctx, new AnalysisResult.Evidence(500, "OCR", "chapter one Key points", "x")));
    assertFalse(ver.timestampCovered(ctx, new AnalysisResult.Evidence(60000, "ASR", "Sales", "x")));
  }

  @Test
  void reservedPrefixesDoNotAliasOtherModes() {
    assertNotEquals(
        AnalysisTaskKeys.goalDigest("LEARNING␟Course", AnalysisMode.GENERAL),
        AnalysisTaskKeys.goalDigest("Course", AnalysisMode.LEARNING));
  }

  @Test
  void capAppliesToFirstSegment() {
    var context =
        new VideoContext(
            "x",
            "g",
            List.of(new VideoContext.VideoSegment(0, 1000, "a".repeat(34000), null, null)));
    var selected =
        new LongVideoContextService(mock(AgentTelemetry.class), null, null, null, null)
            .selectRelevant(context);
    assertTrue(selected.transcriptText().length() <= 24000);
    assertFalse(selected.transcriptText().isEmpty());
  }

  @Test
  void unrelatedSearchIsEmpty() {
    var ds = mock(AiModelClient.class);
    var emb = mock(EmbeddingUtils.class);
    when(ds.planRetrieval(anyString()))
        .thenReturn(new VideoRetrievalIntent("quantum", List.of("quantum"), List.of()));
    var retrieval =
        new VideoEvidenceRetrievalService(
            mock(com.example.server.service.VectorRepair.class),
            ds,
            emb,
            null,
            mock(AgentTelemetry.class));
    var seg =
        new VideoContext.VideoSegment(
            0, 60000, "Sales decreased", List.of("chapter one"), List.of());
    assertTrue(
        retrieval
            .search(
                null,
                "quantum",
                List.of(new VideoChunk(0, 300000, "intro", null, List.of(seg), null)))
            .isEmpty());
  }

  @Test
  void failedDispatchIsObservableByPolling() {
    var ck = mock(AgentCheckpointService.class);
    when(ck.loadStage(anyLong(), anyString(), any())).thenReturn(TaskStage.DISPATCH_FAILED);
    assertEquals(
        TaskStatus.State.FAILED,
        new AnalysisStatusService(ck, mock(AnalysisDispatchService.class))
            .current(1L, "g")
            .state());
  }

  @Test
  void resumeValidDraftAndEnforceFinalCriticBudget() {

    var ds = mock(AiModelClient.class);
    var t = mock(AgentTelemetry.class);
    var cp = mock(AgentCheckpointService.class);
    var events = mock(TaskEventService.class);
    var context =
        new VideoContext(
            "test", "g", List.of(new VideoContext.VideoSegment(0, 1000, "evidence", null, null)));
    var plan = new AgentState.AgentPlan("g", List.of("summarize"));
    var res =
        new AnalysisResult(
            "draft",
            List.of("claim"),
            List.of(new AnalysisResult.Evidence(0, "ASR", "evidence", "claim")),
            null,
            null);
    var ok =
        new AgentState.CriticResult(
            true,
            null,
            null,
            null,
            null,
            List.of(new AgentState.ClaimCheck("claim", 0L, "ENTAILED", "fixture rationale")));
    var draft = new AgentState("g", plan, res, null, 1);
    var loop =
        new AgentLoopService(
            ds,
            new LongVideoContextService(t, null, null, null, null),
            cp,
            t,
            new EvidenceVerificationService(),
            events,
            2,
            20000,
            100,
            0);
    when(t.currentUsage()).thenReturn(new AgentTelemetry.BudgetUsage(0, 0));
    when(cp.loadCriticState(1L, "g", AnalysisMode.GENERAL)).thenReturn(draft);
    when(ds.execute(any(), any(), any(), any())).thenReturn(res);
    when(ds.critique(any(), any(), any(), any())).thenReturn(ok);
    var done = loop.run(1L, context);

    assertTrue(done.critique().passed());
    assertEquals(1, done.round());
    verify(ds, never()).execute(any(), any(), any(), any());
    when(cp.loadPlan(2L, "g", AnalysisMode.GENERAL)).thenReturn(plan);
    when(ds.critique(any(), any(), any(), any()))
        .thenAnswer(
            i -> {
              when(t.currentUsage()).thenReturn(new AgentTelemetry.BudgetUsage(101, 0));
              return ok;
            });
    assertThrows(AgentLoopService.BudgetExceededException.class, () -> loop.run(2L, context));
  }

  @Test
  void missingFrameTimestampInterpolatesOnlyItsOwnSlot() {
    assertEquals(6000, VideoContextService.estimateTimestamp(List.of(0L, -1L, 12000L), 1, 14000L));
    assertEquals(13999, VideoContextService.estimateTimestamp(List.of(0L, 12000L), 2, 14000L));
  }

  @Test
  void sharedClientFixtureUsesActualEventContract() throws Exception {
    var json = new com.fasterxml.jackson.databind.ObjectMapper();
    var events =
        json.readValue(
            java.nio.file.Files.readString(
                java.nio.file.Path.of("../test-fixtures/task-events.json")),
            TaskEvent[].class);
    assertEquals(TaskStatus.State.QUEUED, events[0].state());
    assertEquals(TaskStage.PLAN_COMPLETED, events[1].stage());
    assertEquals(
        TaskEvent.of(new TaskStatus(TaskStatus.State.COMPLETED, "Time [100:00]", null), null),
        events[2]);
    assertTrue(events[2].terminal());
  }

  @Test
  void goldenReviewChecksExpectedSectionsTimeAndCounterexample() throws Exception {
    try (var input = getClass().getResourceAsStream("/evaluation/golden-video-tasks.json")) {
      var tasks =
          new com.fasterxml.jackson.databind.ObjectMapper()
              .readValue(input, OfflineAgentEvaluationRunner.GoldenTask[].class);
      assertEquals(4, java.util.Arrays.stream(tasks).map(t -> t.mode()).distinct().count());
      var task = tasks[tasks.length - 1];
      var sections =
          task.requiredSections().stream()
              .map(k -> new AnalysisResult.Section(k, k, List.of("Has content")))
              .toList();
      var evidence =
          List.of(
              new AnalysisResult.Evidence(
                  61000,
                  "ASR",
                  "Sales decreased by 1.5% this period",
                  "Sales decreased by 1.5% this period"));
      assertTrue(
          task.matches(
              new AnalysisResult(
                  "Verification",
                  List.of("Sales decreased by 1.5% this period"),
                  evidence,
                  null,
                  sections)));
      assertFalse(
          task.matches(
              new AnalysisResult(
                  "Verification",
                  List.of("Sales increased by 25% this period"),
                  evidence,
                  null,
                  sections)));
      assertFalse(
          task.matches(
              new AnalysisResult(
                  "Verification",
                  List.of("sales  increased by 25% this period"),
                  evidence,
                  null,
                  sections)));
      assertFalse(
          task.matches(
              new AnalysisResult(
                  "Verification",
                  List.of("Sales decreased by 1.5% this period"),
                  evidence,
                  null,
                  List.of())));
    }
  }
}
