package com.example.server.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.example.server.dto.VideoChunk;
import com.example.server.dto.VideoContext.VideoSegment;
import com.example.server.utils.AiModelClient;
import com.example.server.utils.EmbeddingUtils;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class VideoChunkingServiceTest {
  @Test
  void preservesSortedWindowBoundariesAndSkipsEmptyWindows() {
    AiModelClient model = mock(AiModelClient.class);
    EmbeddingUtils embeddings = mock(EmbeddingUtils.class);
    when(model.summarizeChunk(anyList()))
        .thenReturn(new VideoChunk.ChunkSummary("summary", List.of("term")));
    when(embeddings.embed(anyString())).thenReturn(List.of(1.0));
    VideoChunkingService service =
        new VideoChunkingService(model, embeddings, mock(AgentTelemetry.class));
    VideoSegment first = segment(0);
    VideoSegment boundary = segment(300_000);
    VideoSegment beforeBoundary = segment(299_999);
    VideoSegment distant = segment(31_536_000_000L);

    List<VideoChunk> chunks =
        service.build(Arrays.asList(distant, boundary, null, beforeBoundary, first));

    assertEquals(
        List.of(0L, 300_000L, 31_536_000_000L),
        chunks.stream().map(VideoChunk::startTime).toList());
    assertEquals(List.of(first, beforeBoundary), chunks.get(0).rawSegments());
    assertEquals(List.of(boundary), chunks.get(1).rawSegments());
    assertEquals(List.of(distant), chunks.get(2).rawSegments());
    assertEquals(31_536_300_000L, chunks.get(2).endTime());
    verify(model, times(3)).summarizeChunk(anyList());
    verify(embeddings, times(3)).embed("summary\nterm");
    assertTrue(service.build(Arrays.asList((VideoSegment) null)).isEmpty());
  }

  @Test
  void providerFailuresKeepOriginalEvidenceAndFallbackSummary() {
    AiModelClient model = mock(AiModelClient.class);
    EmbeddingUtils embeddings = mock(EmbeddingUtils.class);
    when(model.summarizeChunk(anyList())).thenThrow(new IllegalStateException("offline"));
    when(embeddings.embed(anyString())).thenThrow(new IllegalStateException("offline"));
    VideoSegment evidence = new VideoSegment(0, 60_000, "speech", List.of("OCR"), List.of("frame"));
    List<VideoChunk> chunks =
        new VideoChunkingService(model, embeddings, mock(AgentTelemetry.class))
            .build(List.of(evidence));
    assertEquals("speech OCR", chunks.get(0).segmentSummary());
    assertEquals(List.of(evidence), chunks.get(0).rawSegments());
    assertTrue(chunks.get(0).embedding().isEmpty());
  }

  private VideoSegment segment(long start) {
    return new VideoSegment(start, start + 1, "text", List.of(), List.of());
  }

  @Test
  void resumesAfterEmbeddingDeadlineWithoutRepeatingCompletedSummaries() {
    var model = mock(AiModelClient.class);
    var embedding = mock(EmbeddingUtils.class);
    when(model.summarizeChunk(anyList()))
        .thenReturn(new VideoChunk.ChunkSummary("summary", List.of()));
    when(embedding.embed(anyString()))
        .thenReturn(List.of(1d))
        .thenThrow(new AgentExecutionBudget.DeadlineExceededException("expired"))
        .thenReturn(List.of(2d));
    var service = new VideoChunkingService(model, embedding, mock(AgentTelemetry.class));
    var saved = new java.util.HashMap<Long, VideoChunk>();
    var input = List.of(segment(0), segment(300000));
    assertThrows(
        AgentExecutionBudget.DeadlineExceededException.class,
        () -> service.build(input, saved::get, c -> saved.put(c.startMs(), c)));
    assertEquals(2, saved.size());
    assertTrue(saved.get(300000L).embedding().isEmpty());
    var chunks = service.build(input, saved::get, c -> saved.put(c.startMs(), c));
    assertEquals(List.of(1d), chunks.getFirst().embedding());
    assertEquals(List.of(2d), chunks.getLast().embedding());
    verify(model, times(2)).summarizeChunk(anyList());
    verify(embedding, times(3)).embed(anyString());
  }

  @Test
  void mismatchedSourceDoesNotReuseAnOldPartialChunk() {
    var model = mock(AiModelClient.class);
    var embedding = mock(EmbeddingUtils.class);
    when(model.summarizeChunk(anyList())).thenReturn(new VideoChunk.ChunkSummary("new", List.of()));
    when(embedding.embed(anyString())).thenReturn(List.of(2d));
    var old =
        new VideoChunk(
            0,
            300000,
            "old",
            List.of(),
            List.of(new VideoSegment(0, 1, "changed", List.of(), List.of())),
            List.of(1d));
    var service = new VideoChunkingService(model, embedding, mock(AgentTelemetry.class));
    assertEquals(
        "new",
        service.build(List.of(segment(0)), start -> old, c -> {}).getFirst().segmentSummary());
    verify(model).summarizeChunk(anyList());
  }

  @Test
  void repairsOnlyMissingEmbeddingsAndPersistsPartialSuccess() {
    var model = mock(AiModelClient.class);
    var embedding = mock(EmbeddingUtils.class);
    when(embedding.embed("first")).thenReturn(List.of(1d));
    when(embedding.embed("second"))
        .thenThrow(new IllegalStateException("offline"))
        .thenReturn(List.of(2d));
    var service = new VideoChunkingService(model, embedding, mock(AgentTelemetry.class));
    var chunks =
        List.of(
            new VideoChunk(0, 1, "first", List.of(), List.of(), List.of()),
            new VideoChunk(1, 2, "second", List.of(), List.of(), List.of()));
    var saved = new java.util.ArrayList<List<VideoChunk>>();
    var partial = service.repairEmbeddings(chunks, saved::add);
    assertEquals(1, saved.size());
    assertTrue(partial.getLast().embedding().isEmpty());
    var complete = service.repairEmbeddings(partial, saved::add);
    assertEquals(2, saved.size());
    assertEquals(List.of(2d), complete.getLast().embedding());
    verify(embedding, times(1)).embed("first");
    verify(embedding, times(2)).embed("second");
    verifyNoInteractions(model);
  }

  @Test
  void invalidVectorsRemainPendingButTextlessChunksNeedNoEmbedding() {
    var embedding = mock(EmbeddingUtils.class);
    when(embedding.embed(anyString())).thenReturn(List.of(Double.NaN));
    var service =
        new VideoChunkingService(mock(AiModelClient.class), embedding, mock(AgentTelemetry.class));
    var text = new VideoChunk(0, 1, "text", List.of(), List.of(), List.of());
    var empty = new VideoChunk(1, 2, "", List.of(), List.of(), List.of());
    var saves = new java.util.ArrayList<List<VideoChunk>>();
    var result = service.repairEmbeddings(List.of(text, empty), saves::add);
    assertEquals(1, VideoChunkingService.expectedVectors(result));
    assertTrue(VideoChunkingService.needsEmbedding(result.getFirst()));
    assertFalse(VideoChunkingService.needsEmbedding(result.getLast()));
    assertTrue(saves.isEmpty());
    verify(embedding, times(1)).embed("text");
  }
}
