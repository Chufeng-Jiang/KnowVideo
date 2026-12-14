package com.example.server.service;

import com.example.server.dto.VideoChunk;
import com.example.server.dto.VideoContext;
import com.example.server.utils.AiModelClient;
import com.example.server.utils.EmbeddingUtils;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;

/** Organize long videos into persistent, searchable five-minute knowledge chunks. */
@Service
public class VideoChunkingService {

  private static final long CHUNK_MS = 5 * 60 * 1000L;

  private final AiModelClient modelClient;
  private final EmbeddingUtils embeddingUtils;
  private final AgentTelemetry telemetry;

  public VideoChunkingService(
      AiModelClient modelClient, EmbeddingUtils embeddingUtils, AgentTelemetry telemetry) {
    this.modelClient = modelClient;
    this.embeddingUtils = embeddingUtils;
    this.telemetry = telemetry;
  }

  public List<VideoChunk> build(List<VideoContext.VideoSegment> segments) {
    return build(segments, start -> null, chunk -> {});
  }

  public List<VideoChunk> build(
      List<VideoContext.VideoSegment> segments,
      java.util.function.LongFunction<VideoChunk> load,
      java.util.function.Consumer<VideoChunk> save) {
    if (segments.isEmpty()) return List.of();

    List<VideoContext.VideoSegment> orderedSegments =
        segments.stream()
            .filter(Objects::nonNull)
            .sorted(Comparator.comparingLong(VideoContext.VideoSegment::startMs))
            .toList();
    if (orderedSegments.isEmpty()) return List.of();

    List<VideoChunk> chunks = new ArrayList<>();
    int cursor = 0;
    while (cursor < orderedSegments.size()) {
      long start = orderedSegments.get(cursor).startMs() / CHUNK_MS * CHUNK_MS;
      long end = start + CHUNK_MS;
      int first = cursor;
      while (cursor < orderedSegments.size() && orderedSegments.get(cursor).startMs() < end) {
        cursor++;
      }
      List<VideoContext.VideoSegment> rawSegments = orderedSegments.subList(first, cursor);

      AgentExecutionBudget.check("Building video chunks");
      VideoChunk chunk = load.apply(start);
      if (chunk == null || chunk.endMs() != end || !chunk.rawSegments().equals(rawSegments)) {
        VideoChunk.ChunkSummary summary = summarize(rawSegments);
        chunk =
            new VideoChunk(
                start,
                end,
                summary.segmentSummary(),
                normalizeTexts(summary.keywords()),
                rawSegments,
                List.of());
        // Persist the summary before the embedding call, which may exhaust the deadline.
        save.accept(chunk);
      }
      if (needsEmbedding(chunk)) {
        VideoChunk repaired = withEmbedding(chunk, embed(embeddingInput(chunk)));
        if (EmbeddingUtils.validVector(repaired.embedding())) {
          chunk = repaired;
          save.accept(chunk);
        }
      }
      chunks.add(chunk);
    }
    return chunks;
  }

  static String embeddingInput(VideoChunk chunk) {
    String text = (chunk.segmentSummary() + "\n" + String.join(" ", chunk.keywords())).trim();
    if (!text.isBlank()) return text;
    return chunk.rawSegments().stream()
        .map(s -> s.transcript() + " " + String.join(" ", s.ocrTexts()))
        .collect(java.util.stream.Collectors.joining(" "))
        .trim();
  }

  static boolean needsEmbedding(VideoChunk chunk) {
    return !embeddingInput(chunk).isBlank() && !EmbeddingUtils.validVector(chunk.embedding());
  }

  static int expectedVectors(List<VideoChunk> chunks) {
    return (int) chunks.stream().filter(c -> !embeddingInput(c).isBlank()).count();
  }

  public List<VideoChunk> repairEmbeddings(
      List<VideoChunk> chunks, java.util.function.Consumer<List<VideoChunk>> save) {
    var repaired = new ArrayList<>(chunks);
    for (int i = 0; i < repaired.size(); i++) {
      AgentExecutionBudget.check("Repairing chunk embeddings");
      var chunk = repaired.get(i);
      if (!needsEmbedding(chunk)) continue;
      var vector = embed(embeddingInput(chunk));
      if (!EmbeddingUtils.validVector(vector)) continue;
      repaired.set(i, withEmbedding(chunk, vector));
      save.accept(List.copyOf(repaired));
    }
    return List.copyOf(repaired);
  }

  private VideoChunk withEmbedding(VideoChunk chunk, List<Double> vector) {
    return new VideoChunk(
        chunk.startMs(),
        chunk.endMs(),
        chunk.segmentSummary(),
        chunk.keywords(),
        chunk.rawSegments(),
        vector);
  }

  private VideoChunk.ChunkSummary summarize(List<VideoContext.VideoSegment> segments) {
    try {
      return modelClient.summarizeChunk(segments);
    } catch (RuntimeException e) {
      AgentExecutionBudget.propagateCancellation(e);
      telemetry.incrementCurrent("summaryFallbacks", 1);
      String rawText =
          segments.stream()
              .map(
                  segment ->
                      segment.transcript()
                          + " "
                          + String.join(" ", normalizeTexts(segment.ocrTexts())))
              .filter(text -> !text.isBlank())
              .collect(java.util.stream.Collectors.joining(" "));
      String summary = rawText.length() <= 500 ? rawText : rawText.substring(0, 500);
      return new VideoChunk.ChunkSummary(summary, List.of());
    }
  }

  private List<Double> embed(String text) {
    try {
      return embeddingUtils.embed(text);
    } catch (RuntimeException e) {
      AgentExecutionBudget.propagateCancellation(e);
      telemetry.incrementCurrent("embeddingFallbacks", 1);
      return List.of();
    }
  }

  private List<String> normalizeTexts(List<String> values) {
    if (values == null) return List.of();
    return values.stream()
        .filter(Objects::nonNull)
        .map(String::trim)
        .filter(value -> !value.isBlank())
        .distinct()
        .toList();
  }
}
