package com.example.server.service;

import com.example.server.dto.TranscriptSegment;
import com.example.server.utils.MediaProcessRunner;
import com.example.server.utils.SpeechTranscriptionClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class SegmentedTranscriptionService {

  private static final Logger log = LoggerFactory.getLogger(SegmentedTranscriptionService.class);
  private static final long SEGMENT_MS = 60_000L;
  private static final Pattern AUDIO_PART = Pattern.compile("audio_[0-9]+\\.mp3");

  private final SpeechTranscriptionClient speechClient;
  private final AgentTelemetry telemetry;
  private final MediaProcessRunner processes;

  private final org.springframework.data.redis.core.StringRedisTemplate redis;
  private final String model;

  public SegmentedTranscriptionService(
      org.springframework.data.redis.core.StringRedisTemplate redis,
      @org.springframework.beans.factory.annotation.Value("${ai.asr.model}") String model,
      SpeechTranscriptionClient speechClient,
      AgentTelemetry telemetry,
      MediaProcessRunner processes) {
    this.redis = redis;
    this.model = model;
    this.speechClient = speechClient;
    this.telemetry = telemetry;
    this.processes = processes;
  }

  public List<TranscriptSegment> transcribe(String videoPath, Path audioDir, String traceId)
      throws Exception {
    Files.createDirectories(audioDir);
    Path outputPattern = audioDir.resolve("audio_%03d.mp3");
    processes.ffmpeg(
        List.of(
            "-y",
            "-i",
            videoPath,
            "-vn",
            "-acodec",
            "libmp3lame",
            "-f",
            "segment",
            "-segment_time",
            "60",
            "-reset_timestamps",
            "1",
            outputPattern.toString()),
        null,
        Duration.ofMinutes(15));

    List<Path> audioFiles;
    try (var paths = Files.list(audioDir)) {
      audioFiles =
          paths
              .filter(Files::isRegularFile)
              .filter(path -> AUDIO_PART.matcher(path.getFileName().toString()).matches())
              .sorted(Comparator.comparingInt(this::segmentIndex))
              .toList();
    }

    String cacheKey =
        "asr:partial:"
            + com.example.server.utils.AnalysisTaskKeys.goalDigest(
                model + "|" + videoPath.split("[?]", 2)[0]);
    List<TranscriptSegment> result = new ArrayList<>();
    var missing = new java.util.ArrayList<Long>();
    int failedSegments = 0;
    RuntimeException lastSegmentError = null;
    for (int i = 0; i < audioFiles.size(); i++) {
      if (Thread.currentThread().isInterrupted()) throw new InterruptedException("ASR interrupted");
      Path audioFile = audioFiles.get(i);
      long segmentIndex = segmentIndex(audioFile);
      try {
        String field = segmentIndex + ":" + digest(audioFile);
        String text = null;
        try {
          Object cached = redis.opsForHash().get(cacheKey, field);
          if (cached instanceof String value) text = value;
        } catch (RuntimeException unavailable) {
          telemetry.increment(traceId, "asrCacheErrors", 1);
        }
        if (text == null) {
          telemetry.increment(traceId, "asrCalls", 1);
          text = speechClient.audioToText(audioFile.toString());
          if (text != null && !text.isBlank()) {
            try {
              redis.opsForHash().put(cacheKey, field, text);
              redis.expire(cacheKey, java.time.Duration.ofHours(2));
            } catch (RuntimeException unavailable) {
              telemetry.increment(traceId, "asrCacheErrors", 1);
            }
          }
        } else telemetry.increment(traceId, "asrCacheHits", 1);
        if (text != null && !text.isBlank()) {
          result.add(
              new TranscriptSegment(
                  segmentIndex * SEGMENT_MS, (segmentIndex + 1) * SEGMENT_MS, text));
        }
      } catch (RuntimeException e) {
        if (e instanceof IllegalArgumentException) throw e;
        missing.add(segmentIndex);
        failedSegments++;
        lastSegmentError = e;
        telemetry.increment(traceId, "asrSegmentFailures", 1);
        log.warn("asr_segment_failed segment={} file={}", i, audioFile.getFileName(), e);
      }
    }
    if (result.isEmpty() && failedSegments > 0) {
      // Preserve the cause: SpeechTranscriptionClient distinguishes retryable 429/5xx errors from
      // invalid 4xx
      // requests.
      // Without the cause, the consumer sees only a generic IllegalStateException,
      // and may retry the entire ASR+LLM pipeline for invalid parameters as if they were transient
      // failures.
      throw new IllegalStateException("All ASR segments failed", lastSegmentError);
    }
    if (!missing.isEmpty()) throw new IncompleteTranscript(missing, result, lastSegmentError);
    try {
      redis.delete(cacheKey);
    } catch (RuntimeException unavailable) {
      telemetry.increment(traceId, "asrCacheErrors", 1);
    }
    return result;
  }

  private int segmentIndex(Path file) {
    String name = file.getFileName().toString();
    return Integer.parseInt(name.substring("audio_".length(), name.length() - ".mp3".length()));
  }

  public String transcribeToText(String videoPath) {
    Path workDir =
        Path.of(System.getProperty("java.io.tmpdir"), "transcription-" + UUID.randomUUID());
    try {
      var meta = processes.probe(videoPath);
      if (!meta.hasAudio()) throw new IllegalArgumentException("The video has no audio track");
      try {
        return transcribe(videoPath, workDir, null).stream()
            .map(TranscriptSegment::text)
            .filter(text -> !text.isBlank())
            .collect(java.util.stream.Collectors.joining("\n"));
      } catch (IncompleteTranscript partial) {
        partial.durationMs = meta.durationMs();
        throw partial;
      }
    } catch (IncompleteTranscript partial) {
      throw partial;
    } catch (Exception e) {
      if (e instanceof InterruptedException) Thread.currentThread().interrupt();
      throw new IllegalStateException("Video transcription failed", e);
    } finally {
      deleteDirectory(workDir);
    }
  }

  private void deleteDirectory(Path directory) {
    if (!Files.exists(directory)) return;
    try (var paths = Files.walk(directory)) {
      paths
          .sorted(Comparator.reverseOrder())
          .forEach(
              path -> {
                try {
                  Files.deleteIfExists(path);
                } catch (Exception e) {
                  log.warn("transcription_temporary_file_cleanup_failed path={}", path, e);
                }
              });
    } catch (Exception e) {
      log.warn("transcription_temporary_directory_cleanup_failed path={}", directory, e);
    }
  }

  public static class IncompleteTranscript extends IllegalStateException {
    private final List<Long> missing;

    private final List<TranscriptSegment> recognized;
    private long durationMs = Long.MAX_VALUE;

    IncompleteTranscript(List<Long> missing, List<TranscriptSegment> recognized, Throwable error) {
      super(
          "Partial transcription failure; missing minute segments " + missing + ", please retry",
          error);
      this.recognized = List.copyOf(recognized);
      this.missing = List.copyOf(missing);
    }

    public String display() {
      return display(durationMs);
    }

    String display(long durationMs) {
      String gaps =
          missing.stream()
              .map(
                  i ->
                      (i * 60)
                          + "–"
                          + Math.min(
                              (i + 1) * 60,
                              (durationMs == Long.MAX_VALUE
                                  ? Long.MAX_VALUE
                                  : (durationMs + 999) / 1000))
                          + " s")
              .collect(java.util.stream.Collectors.joining("、"));
      return "Partial transcript; missing "
          + gaps
          + ". Retrying extraction prioritizes the missing segments.\n\n"
          + recognized.stream()
              .map(s -> "[" + s.startMs() / 1000 + " s] " + s.text())
              .collect(java.util.stream.Collectors.joining("\n"));
    }

    public List<Long> missing() {
      return missing;
    }
  }

  private static String digest(Path audio) throws Exception {
    var digest = java.security.MessageDigest.getInstance("SHA-256");
    try (var in = new java.security.DigestInputStream(Files.newInputStream(audio), digest)) {
      in.transferTo(java.io.OutputStream.nullOutputStream());
    }
    return java.util.HexFormat.of().formatHex(digest.digest());
  }
}
