package com.example.server.service;

import com.example.server.dto.VideoChunk;
import com.example.server.dto.VideoContext;
import com.example.server.dto.VideoEvidenceHit;
import com.example.server.dto.VideoRetrievalIntent;
import com.example.server.utils.AiModelClient;
import com.example.server.utils.EmbeddingUtils;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * Query-aware evidence retrieval: semantic recall finds spoken content; OCR finds on-screen text.
 */
@Service
public class VideoEvidenceRetrievalService {

  private static final java.util.regex.Pattern WHITESPACE = java.util.regex.Pattern.compile("\\s+");
  private static final int TOP_K = 3;
  private static final int MAX_USER_HITS = 8;
  private static final int MAX_SNIPPET_LENGTH = 180;

  private final AiModelClient modelClient;
  private final EmbeddingUtils embeddingUtils;
  private final QdrantVectorStore vectorStore;
  private final AgentTelemetry telemetry;

  private final VectorRepair repair;

  public VideoEvidenceRetrievalService(
      VectorRepair repair,
      AiModelClient modelClient,
      EmbeddingUtils embeddingUtils,
      QdrantVectorStore vectorStore,
      AgentTelemetry telemetry) {
    this.repair = repair;
    this.modelClient = modelClient;
    this.embeddingUtils = embeddingUtils;
    this.vectorStore = vectorStore;
    this.telemetry = telemetry;
  }

  public List<VideoContext.VideoSegment> retrieve(
      Long mediaId, String goal, List<VideoChunk> chunks) {
    return rank(mediaId, goal, chunks).stream().map(ScoredSegment::segment).toList();
  }

  public List<VideoEvidenceHit> search(Long mediaId, String query, List<VideoChunk> chunks) {
    return rank(mediaId, query, chunks).stream()
        .filter(s -> s.score() > 0.05 || s.transcriptScore() > 0 || s.visualScore() > 0)
        .limit(MAX_USER_HITS)
        .map(this::toHit)
        .toList();
  }

  private List<ScoredSegment> rank(Long mediaId, String goal, List<VideoChunk> chunks) {
    if (chunks.isEmpty()) return List.of();
    VideoRetrievalIntent rawIntent = retrievalIntent(goal);
    VideoRetrievalIntent intent =
        new VideoRetrievalIntent(
            rawIntent.semanticQuery(),
            normalizedTerms(rawIntent.keywords()),
            normalizedTerms(rawIntent.visualKeywords()));
    List<Double> queryEmbedding = embed(intent.semanticQuery());
    double queryNorm = Math.sqrt(queryEmbedding.stream().mapToDouble(v -> v * v).sum());
    Map<String, Double> vectorScores = vectorScores(mediaId, queryEmbedding);

    // Keep the same stable top three without retaining and sorting every scored chunk.
    List<ScoredChunk> rankedChunks = new java.util.ArrayList<>(TOP_K + 1);
    for (VideoChunk chunk : chunks) {
      AgentExecutionBudget.check("Ranking video evidence");
      var candidate =
          new ScoredChunk(chunk, score(intent, queryEmbedding, queryNorm, vectorScores, chunk));
      int position = 0;
      while (position < rankedChunks.size()
          && Double.compare(candidate.score(), rankedChunks.get(position).score()) <= 0) position++;
      if (position < TOP_K) {
        rankedChunks.add(position, candidate);
        if (rankedChunks.size() > TOP_K) rankedChunks.remove(TOP_K);
      }
    }
    if (!rankedChunks.isEmpty()) {
      telemetry.valueCurrent("retrievalTopScore", rankedChunks.get(0).score());
      telemetry.incrementCurrent("retrievalChunks", rankedChunks.size());
    }
    return rankedChunks.stream()
        .flatMap(
            chunk ->
                chunk.chunk().rawSegments().stream()
                    .map(segment -> scoreSegment(intent, chunk.score(), segment)))
        .sorted(
            Comparator.comparingDouble(ScoredSegment::score)
                .reversed()
                .thenComparingLong(result -> result.segment().startMs()))
        .toList();
  }

  public void index(Long mediaId, List<VideoChunk> chunks) {
    try {
      int written = vectorStore.upsert(mediaId, chunks);
      if (!chunks.isEmpty()
          && chunks.stream().noneMatch(VideoChunkingService::needsEmbedding)
          && written == VideoChunkingService.expectedVectors(chunks)) repair.complete(mediaId);
      telemetry.incrementCurrent("vectorStoreWrites", written);
      telemetry.incrementCurrent("vectorStoreSkipped", chunks.size() - written);
    } catch (RuntimeException e) {

      AgentExecutionBudget.propagateCancellation(e);
      // Fall back to in-memory vectors and keywords if the vector store fails, preserving the main
      // analysis flow.
      telemetry.incrementCurrent("vectorStoreFallbacks", 1);
    }
  }

  private double score(
      VideoRetrievalIntent intent,
      List<Double> queryEmbedding,
      double queryNorm,
      Map<String, Double> vectorScores,
      VideoChunk chunk) {
    Double remoteScore = vectorScores.get(chunkKey(chunk));
    double semanticScore =
        remoteScore == null ? cosine(queryEmbedding, queryNorm, chunk.embedding()) : remoteScore;
    return semanticScore * 0.6
        + (intent.keywords().isEmpty() ? 0 : termScore(intent.keywords(), searchableText(chunk)))
            * 0.25
        + (intent.visualKeywords().isEmpty()
                ? 0
                : termScore(intent.visualKeywords(), visualText(chunk)))
            * 0.15;
  }

  private Map<String, Double> vectorScores(Long mediaId, List<Double> queryEmbedding) {
    Map<String, Double> scores = new LinkedHashMap<>();
    if (mediaId == null || queryEmbedding.isEmpty()) return scores;
    try {
      vectorStore
          .search(mediaId, queryEmbedding, TOP_K * 2)
          .forEach(hit -> scores.put(hit.startMs() + ":" + hit.endMs(), hit.score()));
    } catch (RuntimeException e) {
      AgentExecutionBudget.propagateCancellation(e);
      telemetry.incrementCurrent("vectorStoreFallbacks", 1);
    }
    return scores;
  }

  private ScoredSegment scoreSegment(
      VideoRetrievalIntent intent, double chunkScore, VideoContext.VideoSegment segment) {
    double transcriptScore = termScore(intent.keywords(), segment.transcript());
    double visualScore =
        termScore(intent.visualKeywords(), String.join(" ", normalizedOcrTexts(segment)));
    return new ScoredSegment(
        segment,
        chunkScore * 0.55 + transcriptScore * 0.25 + visualScore * 0.20,
        transcriptScore,
        visualScore);
  }

  private VideoEvidenceHit toHit(ScoredSegment result) {
    VideoContext.VideoSegment segment = result.segment();
    List<String> ocrTexts = normalizedOcrTexts(segment);
    boolean hasTranscript = !segment.transcript().isBlank();
    boolean hasOcr = !ocrTexts.isEmpty();
    String source =
        hasTranscript && hasOcr
            ? "ASR+OCR"
            : hasOcr ? "OCR" : hasTranscript ? "ASR" : "Time segment";
    String ocrText = String.join(" ", ocrTexts);
    String preferred =
        result.visualScore() > result.transcriptScore() ? ocrText : segment.transcript();
    if (preferred.isBlank()) preferred = hasOcr ? ocrText : segment.transcript();
    if (preferred.isBlank()) preferred = "No text available for this segment";
    return new VideoEvidenceHit(
        segment.startMs(),
        segment.endMs(),
        source,
        abbreviate(preferred),
        segment.transcript(),
        ocrTexts);
  }

  private String searchableText(VideoChunk chunk) {
    return String.join(
        " ",
        chunk.segmentSummary(),
        String.join(" ", chunk.keywords()),
        chunk.rawSegments().stream()
            .map(s -> s.transcript() + " " + String.join(" ", s.ocrTexts()))
            .collect(java.util.stream.Collectors.joining(" ")));
  }

  private String visualText(VideoChunk chunk) {
    return chunk.rawSegments().stream()
        .flatMap(segment -> normalizedOcrTexts(segment).stream())
        .collect(java.util.stream.Collectors.joining(" "));
  }

  private List<String> normalizedOcrTexts(VideoContext.VideoSegment segment) {
    return segment.ocrTexts().stream()
        .filter(java.util.Objects::nonNull)
        .map(String::trim)
        .filter(text -> !text.isBlank())
        .distinct()
        .toList();
  }

  private double termScore(List<String> terms, String content) {
    if (terms.isEmpty()) return 0;
    String normalizedContent = normalize(content);
    long matched = terms.stream().filter(normalizedContent::contains).count();
    return (double) matched / terms.size();
  }

  private List<String> normalizedTerms(List<String> terms) {
    return terms.stream().map(this::normalize).filter(t -> !t.isBlank()).distinct().toList();
  }

  private double cosine(List<Double> left, double leftNorm, List<Double> right) {
    if (left.size() != right.size() || left.isEmpty()) return 0;
    double dot = 0;
    double rightLength = 0;
    for (int i = 0; i < left.size(); i++) {
      dot += left.get(i) * right.get(i);
      rightLength += right.get(i) * right.get(i);
    }
    if (leftNorm == 0 || rightLength == 0) return 0;
    return dot / (leftNorm * Math.sqrt(rightLength));
  }

  private VideoRetrievalIntent retrievalIntent(String goal) {
    try {
      VideoRetrievalIntent intent = modelClient.planRetrieval(goal);
      if (!intent.semanticQuery().isBlank()) return intent;
    } catch (RuntimeException e) {
      AgentExecutionBudget.propagateCancellation(e);
      telemetry.incrementCurrent("retrievalIntentFallbacks", 1);
    }
    return new VideoRetrievalIntent(goal, fallbackTerms(goal), fallbackTerms(goal));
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

  private String chunkKey(VideoChunk chunk) {
    return chunk.startTime() + ":" + chunk.endTime();
  }

  private List<String> fallbackTerms(String query) {
    if (query == null || query.isBlank()) return List.of();
    List<String> terms =
        java.util.Arrays.stream(query.trim().split("[\\s，。！？、,.;:：；!?]+"))
            .map(String::trim)
            .filter(term -> term.length() >= 2)
            .distinct()
            .limit(8)
            .toList();
    var words = new java.util.LinkedHashSet<String>(terms);
    var matcher = java.util.regex.Pattern.compile("[\\p{IsHan}]{2,}").matcher(query);
    while (matcher.find() && words.size() < 16) {
      String phrase = matcher.group();
      for (int i = 0; i + 2 <= phrase.length() && words.size() < 16; i++)
        words.add(phrase.substring(i, i + 2));
    }
    return words.isEmpty() ? List.of(query.trim()) : List.copyOf(words);
  }

  private String normalize(String value) {
    return value == null
        ? ""
        : WHITESPACE.matcher(value.toLowerCase(java.util.Locale.ROOT)).replaceAll("");
  }

  private String abbreviate(String value) {
    String normalized = value == null ? "" : value.replaceAll("\\s+", " ").trim();
    return normalized.length() <= MAX_SNIPPET_LENGTH
        ? normalized
        : normalized.substring(0, MAX_SNIPPET_LENGTH) + "...";
  }

  private record ScoredChunk(VideoChunk chunk, double score) {}

  private record ScoredSegment(
      VideoContext.VideoSegment segment,
      double score,
      double transcriptScore,
      double visualScore) {}
}
