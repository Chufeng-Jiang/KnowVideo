package com.example.server.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.example.server.dto.*;
import com.example.server.utils.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class VideoEvidenceRetrievalServiceTest {
  private final AiModelClient model = mock(AiModelClient.class);
  private final EmbeddingUtils embeddings = mock(EmbeddingUtils.class);
  private final QdrantVectorStore vectors = mock(QdrantVectorStore.class);
  private final VideoEvidenceRetrievalService service =
      new VideoEvidenceRetrievalService(
          mock(VectorRepair.class), model, embeddings, vectors, mock(AgentTelemetry.class));

  private VideoChunk chunk(int index, double x, double y, boolean word, boolean visual) {
    var segment =
        new VideoContext.VideoSegment(
            index * 1000L,
            (index + 1) * 1000L,
            word ? "needle" : "other",
            visual ? List.of("slide") : List.of(),
            List.of());
    return new VideoChunk(
        segment.startMs(), segment.endMs(), "", List.of(), List.of(segment), List.of(x, y));
  }

  @Test
  void boundedSelectionMatchesFullSortAcrossLocalAndRemoteScores() {
    when(model.planRetrieval("query"))
        .thenReturn(
            new VideoRetrievalIntent("query", List.of(" NEEDLE ", "needle"), List.of("SLIDE")));
    when(embeddings.embed("query")).thenReturn(List.of(1d, 0d));
    var random = new Random(2741);
    var chunks = new ArrayList<VideoChunk>();
    var scores = new HashMap<VideoChunk, Double>();
    var remote =
        List.of(
            new QdrantVectorStore.VectorHit(0, 1000, 0.98),
            new QdrantVectorStore.VectorHit(1000, 2000, 0.12));
    when(vectors.search(7L, List.of(1d, 0d), 6)).thenReturn(remote);
    for (int i = 0; i < 500; i++) {
      double x = random.nextDouble(), y = random.nextDouble();
      boolean word = random.nextBoolean(), visual = random.nextBoolean();
      var c = chunk(i, x, y, word, visual);
      chunks.add(c);
      double semantic = i == 0 ? 0.98 : i == 1 ? 0.12 : x / Math.sqrt(x * x + y * y);
      scores.put(c, semantic * 0.6 + (word ? 0.25 : 0) + (visual ? 0.15 : 0));
    }
    var expected =
        chunks.stream()
            .sorted(Comparator.comparingDouble((VideoChunk c) -> scores.get(c)).reversed())
            .limit(3)
            .sorted(
                Comparator.comparingDouble(
                        (VideoChunk c) ->
                            scores.get(c) * 0.55
                                + (c.rawSegments().getFirst().transcript().equals("needle")
                                    ? 0.25
                                    : 0)
                                + (c.rawSegments().getFirst().ocrTexts().isEmpty() ? 0 : 0.20))
                    .reversed()
                    .thenComparingLong(VideoChunk::startMs))
            .map(c -> c.rawSegments().getFirst())
            .toList();
    assertEquals(expected, service.retrieve(7L, "query", chunks));
    verify(model, times(1)).planRetrieval("query");
    verify(embeddings, times(1)).embed("query");
  }

  @Test
  void equalScoresRetainInputOrderBeforeTimestampOrdering() {
    when(model.planRetrieval("query"))
        .thenReturn(new VideoRetrievalIntent("query", List.of(), List.of()));
    when(embeddings.embed("query")).thenReturn(List.of(1d, 0d));
    var chunks =
        List.of(
            chunk(9, 1, 0, false, false),
            chunk(7, 1, 0, false, false),
            chunk(5, 1, 0, false, false),
            chunk(0, 1, 0, false, false));
    assertEquals(
        List.of(5000L, 7000L, 9000L),
        service.retrieve(null, "query", chunks).stream()
            .map(VideoContext.VideoSegment::startMs)
            .toList());
  }

  @Test
  void unavailableProvidersStillReturnKeywordMatches() {
    when(model.planRetrieval("needle")).thenThrow(new IllegalStateException("offline"));
    when(embeddings.embed("needle")).thenThrow(new IllegalStateException("offline"));
    var hits =
        service.search(
            7L, "needle", List.of(chunk(0, 0, 0, false, false), chunk(1, 0, 0, true, false)));
    assertEquals(1, hits.size());
    assertEquals(1000L, hits.getFirst().startMs());
    verifyNoInteractions(vectors);
  }

  @Test
  void emptyInputDoesNotCallProviders() {
    assertTrue(service.retrieve(7L, "query", List.of()).isEmpty());
    assertTrue(service.search(7L, "query", List.of()).isEmpty());
    verifyNoInteractions(model, embeddings, vectors);
  }

  @Test
  void searchNormalizationDoesNotDependOnHostLocale() {
    var previous = Locale.getDefault();
    try {
      Locale.setDefault(Locale.forLanguageTag("tr-TR"));
      when(model.planRetrieval("query"))
          .thenReturn(new VideoRetrievalIntent("query", List.of("SLIDE"), List.of("SLIDE")));
      when(embeddings.embed("query")).thenReturn(List.of());
      assertEquals(1, service.search(null, "query", List.of(chunk(0, 0, 0, false, true))).size());
    } finally {
      Locale.setDefault(previous);
    }
  }

  @Test
  void partialVectorWritesDoNotMarkTheMediaAsFullyIndexed() {
    var repair = mock(VectorRepair.class);
    var retrieval =
        new VideoEvidenceRetrievalService(
            repair, model, embeddings, vectors, mock(AgentTelemetry.class));
    var good = chunk(0, 1, 0, true, false);
    var missing = new VideoChunk(1000, 2000, "missing", List.of(), List.of(), List.of());
    when(vectors.upsert(eq(7L), anyList())).thenReturn(1);
    retrieval.index(7L, List.of(good, missing));
    verify(repair, never()).complete(7L);
    retrieval.index(7L, List.of(good, chunk(1, 1, 0, true, false)));
    verify(repair, never()).complete(7L);
    when(vectors.upsert(eq(7L), anyList())).thenReturn(2);
    retrieval.index(7L, List.of(good, chunk(1, 1, 0, true, false)));
    verify(repair).complete(7L);
  }
}
