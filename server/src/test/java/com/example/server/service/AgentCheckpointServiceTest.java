package com.example.server.service;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.server.dto.AgentState;
import com.example.server.dto.AnalysisMode;
import com.example.server.dto.TaskStage;
import com.example.server.repository.AgentCheckpointRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;

class AgentCheckpointServiceTest {

  @Test
  void persistsRevisionBeforeReplacingGoalCheckpoints() {
    StringRedisTemplate redis = mock(StringRedisTemplate.class);
    AgentCheckpointRepository repository = mock(AgentCheckpointRepository.class);
    AgentCheckpointService service =
        new AgentCheckpointService(
            redis,
            repository,
            new MediaCheckpointService(repository),
            new AgentFeedbackService(redis, new ObjectMapper()));
    AgentState.AgentPlan plan =
        new AgentState.AgentPlan("Review again", List.of("Verify the first claim"));

    service.stageRevision(7L, "Review the video", AnalysisMode.REVIEW, plan);

    ArgumentCaptor<Object> revision = ArgumentCaptor.forClass(Object.class);
    verify(repository)
        .writeStandalone(
            eq(7L),
            anyString(),
            anyString(),
            eq("revision"),
            eq(TaskStage.REVISION_PENDING),
            revision.capture());
    when(repository.read(anyLong(), anyString(), anyString(), eq("revision"), any(Class.class)))
        .thenReturn(revision.getValue());

    assertTrue(service.beginStagedRevision(7L, "Review the video", AnalysisMode.REVIEW));
    verify(repository).deleteByPrefix(eq(7L), anyString());
    verify(repository)
        .write(
            eq(7L),
            anyString(),
            anyString(),
            anyString(),
            eq("plan"),
            eq(TaskStage.PLAN_COMPLETED),
            eq(plan));
    verify(repository)
        .writeStandalone(
            eq(7L),
            anyString(),
            anyString(),
            eq("revision"),
            eq(TaskStage.REVISION_APPLIED),
            any());
  }

  @Test
  void missingVectorsStillScheduleRepairAndProgressIsClearedAfterCompletion() {
    var repository = mock(AgentCheckpointRepository.class);
    var service =
        new AgentCheckpointService(
            mock(StringRedisTemplate.class),
            repository,
            new MediaCheckpointService(repository),
            mock(AgentFeedbackService.class));
    service.configureChunkSchema("model", "r1");
    var chunk =
        new com.example.server.dto.VideoChunk(0, 1, "summary", List.of(), List.of(), List.of());
    service.saveChunks(7L, List.of(chunk));
    verify(repository)
        .writeStandalone(
            eq(7L),
            eq(service.pendingVectorKey()),
            anyString(),
            eq("vectorPending"),
            eq(TaskStage.CHUNKS_COMPLETED),
            eq(Boolean.TRUE));
    verify(repository)
        .deleteByPrefix(
            eq(7L),
            org.mockito.ArgumentMatchers.startsWith("media:chunks:v2:"),
            org.mockito.ArgumentMatchers.contains(":chunk-progress:"));
  }

  @Test
  void partialProgressIsSeparateFromCompletedChunksAndScopedByModelRevision() {
    var repository = mock(AgentCheckpointRepository.class);
    var service =
        new AgentCheckpointService(
            mock(StringRedisTemplate.class),
            repository,
            new MediaCheckpointService(repository),
            mock(AgentFeedbackService.class));
    var chunk =
        new com.example.server.dto.VideoChunk(0, 1, "summary", List.of(), List.of(), List.of());
    service.configureChunkSchema("model", "r1");
    service.saveChunkProgress(7L, chunk);
    String firstKey = service.pendingVectorKey();
    service.configureChunkSchema("model", "r2");
    service.saveChunkProgress(7L, chunk);
    org.junit.jupiter.api.Assertions.assertNotEquals(firstKey, service.pendingVectorKey());
    var names = ArgumentCaptor.forClass(String.class);
    verify(repository, org.mockito.Mockito.times(2))
        .writeStandalone(
            eq(7L),
            names.capture(),
            anyString(),
            anyString(),
            eq(TaskStage.CONTEXT_COMPLETED),
            eq(chunk));
    org.junit.jupiter.api.Assertions.assertNotEquals(
        names.getAllValues().get(0), names.getAllValues().get(1));
    verify(repository, org.mockito.Mockito.never())
        .write(anyLong(), anyString(), anyString(), anyString(), anyString(), any(), any());
  }
}
