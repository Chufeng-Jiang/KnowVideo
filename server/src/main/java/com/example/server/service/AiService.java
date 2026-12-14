package com.example.server.service;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.example.server.dto.AgentFeedback;
import com.example.server.dto.AgentState;
import com.example.server.dto.AnalysisMode;
import com.example.server.dto.TaskStage;
import com.example.server.dto.TaskStatus;
import com.example.server.dto.VideoContext;
import com.example.server.dto.VideoEvidenceHit;
import com.example.server.entity.MediaFile;
import com.example.server.mapper.MediaFileMapper;
import com.example.server.service.mode.ModeRegistry;
import com.example.server.utils.AnalysisTaskKeys;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Application entry point for video analysis: orchestrates context building, AgentLoop, and result
 * persistence.
 */
@Service
public class AiService {

  private static final Logger log = LoggerFactory.getLogger(AiService.class);

  /**
   * Wait window for concurrent video-context construction. ASR and keyframe OCR take minutes; five
   * minutes covers most contention. After that, use RocketMQ redelivery instead of waiting locally
   * (see resolveContext）。
   */
  private static final long CONTEXT_LOCK_WAIT_SECONDS = 300;

  /** Content ownership index TTL, comparable to the result reuse key TTL. */
  private static final Duration CONTEXT_OWNER_TTL = Duration.ofDays(7);

  private final MediaFileMapper mediaFileMapper;
  private final VideoContextService videoContextService;
  private final FollowUpService followUpService;
  private final AgentLoopService agentLoopService;
  private final AgentCheckpointService checkpointService;
  private final AgentTelemetry telemetry;
  private final MediaService mediaService;
  private final TaskEventService taskEventService;
  private final RedissonClient redissonClient;
  private final StringRedisTemplate redisTemplate;
  private final ModeRegistry modeRegistry;
  private final EvidenceSearchService evidenceSearchService;

  public AiService(
      MediaFileMapper mediaFileMapper,
      VideoContextService videoContextService,
      FollowUpService followUpService,
      AgentLoopService agentLoopService,
      AgentCheckpointService checkpointService,
      AgentTelemetry telemetry,
      MediaService mediaService,
      TaskEventService taskEventService,
      RedissonClient redissonClient,
      StringRedisTemplate redisTemplate,
      ModeRegistry modeRegistry,
      EvidenceSearchService evidenceSearchService) {
    this.mediaFileMapper = mediaFileMapper;
    this.videoContextService = videoContextService;
    this.followUpService = followUpService;
    this.agentLoopService = agentLoopService;
    this.checkpointService = checkpointService;
    this.telemetry = telemetry;
    this.mediaService = mediaService;
    this.taskEventService = taskEventService;
    this.redissonClient = redissonClient;
    this.redisTemplate = redisTemplate;
    this.modeRegistry = modeRegistry;
    this.evidenceSearchService = evidenceSearchService;
  }

  /** Legacy compatibility: analyze in GENERAL when no mode is specified. */
  public void asyncAnalyze(Long mediaId, String userGoal) {
    asyncAnalyze(mediaId, userGoal, AnalysisMode.GENERAL);
  }

  public void asyncAnalyze(Long mediaId, String userGoal, AnalysisMode mode) {
    AnalysisMode resolvedMode = mode == null ? AnalysisMode.GENERAL : mode;
    String traceId = telemetry.start(mediaId, userGoal, resolvedMode);
    telemetry.bind(traceId);
    long analysisStart = System.nanoTime();
    TaskStage currentStage = TaskStage.VIDEO_CONTEXT;
    MediaFile mediaFile = null;
    try {
      mediaFile = mediaFileMapper.selectById(mediaId);
      if (mediaFile == null) throw new IllegalArgumentException("media does not exist: " + mediaId);
      // Checkpoint key = (mediaId, goalDigest(goal, mode)); different modes never share goal keys.
      // Read with mode to avoid returning a completed result from another mode.
      AgentState agentState = checkpointService.loadResult(mediaId, userGoal, resolvedMode);
      if (agentState != null && agentState.result() != null) {
        VideoContext saved = checkpointService.loadContext(mediaId);
        persistResult(mediaFile, agentState, saved == null ? null : saved.transcriptText());
        telemetry.increment(traceId, "checkpointHits", 1);
        return;
      }

      VideoContext videoContext = resolveContext(mediaFile, userGoal, traceId, resolvedMode);
      AgentExecutionBudget.check("Media processing");
      currentStage = TaskStage.AGENT_LOOP;
      taskEventService.publishAnalysis(
          mediaId,
          userGoal,
          resolvedMode,
          TaskStatus.of(
              TaskStatus.State.PROCESSING,
              "Multimodal context is ready. Agent analysis is starting"),
          TaskStage.AGENT_LOOP);
      long agentStarted = System.nanoTime();
      try {
        agentState = agentLoopService.run(mediaId, videoContext, modeRegistry.of(resolvedMode));
        telemetry.stage(traceId, TaskStage.AGENT_LOOP.name(), agentStarted, true);
      } catch (RuntimeException e) {
        telemetry.stage(traceId, TaskStage.AGENT_LOOP.name(), agentStarted, false);
        throw e;
      }
      persistResult(mediaFile, agentState, videoContext.transcriptText());
      log.info(
          "agent_analysis_completed traceId={} mediaId={} rounds={}",
          traceId,
          mediaId,
          agentState.round());
    } catch (Exception e) {
      try {
        if (mediaFile != null)
          checkpointService.saveFailure(mediaId, userGoal, resolvedMode, currentStage, e);
      } catch (RuntimeException checkpointError) {
        e.addSuppressed(checkpointError);
        log.error(
            "agent_failure_checkpoint_write_failed traceId={} mediaId={}",
            traceId,
            mediaId,
            checkpointError);
      }
      log.error("agent_analysis_failed traceId={} mediaId={}", traceId, mediaId, e);
      if (e instanceof AgentLoopService.BudgetExceededException budgetExceeded) {
        throw budgetExceeded;
      }
      if (e instanceof AgentExecutionBudget.DeadlineExceededException deadline) throw deadline;
      throw new IllegalStateException("AI analysis failed", e);
    } finally {
      telemetry.valueCurrent(
          "analysisWallMs",
          java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - analysisStart));
      telemetry.flush(traceId);
      telemetry.clear();
    }
  }

  /**
   * Build video context (ASR and keyframe OCR).
   *
   * <p>ASR/OCR preprocessing depends on video content rather than the user goal, so reuse it by
   * contentHash. Changing goals or uploading the same video again should not repeat compute and
   * provider costs. Check the mediaId checkpoint, then content-level checkpoint, then build under
   * the content lock.
   */
  private VideoContext resolveContext(
      MediaFile mediaFile, String userGoal, String traceId, AnalysisMode mode) {
    VideoContext checkpoint = checkpointService.loadContext(mediaFile.getId());
    if (checkpoint != null) {
      telemetry.increment(traceId, "contextCheckpointHits", 1);
      return new VideoContext(checkpoint.source(), userGoal, checkpoint.segments());
    }

    String contentHash =
        AnalysisTaskKeys.normalizeContentHash(
            mediaFile.getId(), mediaService.contentHash(mediaFile.getId()));
    VideoContext reused = reuseContentContext(mediaFile, userGoal, traceId, contentHash);
    if (reused != null) return reused;

    // For concurrent goals on one video, only one consumer runs ASR/OCR; the others wait and reuse
    // it.
    RLock contextLock = redissonClient.getLock(AnalysisTaskKeys.contextLock(contentHash));
    boolean locked = false;
    try {
      long waitMillis =
          Math.min(
              TimeUnit.SECONDS.toMillis(CONTEXT_LOCK_WAIT_SECONDS),
              AgentExecutionBudget.remainingMillis());
      locked = contextLock.tryLock(waitMillis, TimeUnit.MILLISECONDS);
      AgentExecutionBudget.check("Waiting for video context lock");
      // Recheck regardless of lock acquisition, starting with this mediaId checkpoint. Concurrent
      // goals may share a mediaId,
      // so the first completion registers the same owner; checking only the ownership index could
      // miss it due to self-ownership,
      // causing a redundant full ASR/OCR run.
      VideoContext own = checkpointService.loadContext(mediaFile.getId());
      if (own != null) {
        telemetry.increment(traceId, "contextCheckpointHits", 1);
        return new VideoContext(own.source(), userGoal, own.segments());
      }
      VideoContext afterWait = reuseContentContext(mediaFile, userGoal, traceId, contentHash);
      if (afterWait != null) return afterWait;

      if (!locked) {
        // Failure to acquire the lock means another consumer is building the context. Do not run it
        // again.
        // Local waiting handles brief contention. Beyond that window, use
        // RocketMQ redelivery; after persistence completes, the redelivered message will hit a
        // reuse check above.
        telemetry.increment(traceId, "contextLockContentions", 1);
        log.warn(
            "context_build_in_progress mediaId={} contentHash={} waitedMs={}",
            mediaFile.getId(),
            contentHash,
            waitMillis);
        throw new IllegalStateException("Context for this video is being built. Try again later");
      }
      return buildContext(mediaFile, userGoal, traceId, contentHash, mode);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(
          "Interrupted while waiting for the video context build lock", e);
    } finally {
      if (locked && contextLock.isHeldByCurrentThread()) contextLock.unlock();
    }
  }

  /**
   * Attach reused content context to the current mediaId and rewrite media URLs, skipping ASR/OCR.
   */
  private VideoContext reuseContentContext(
      MediaFile mediaFile, String userGoal, String traceId, String contentHash) {
    Long ownerMediaId = contextOwner(contentHash);
    if (ownerMediaId == null || ownerMediaId.equals(mediaFile.getId())) return null;

    VideoContext ownerContext = checkpointService.loadContext(ownerMediaId);
    if (ownerContext == null) {
      // Discard stale ownership indexes whose checkpoint expired or was removed; rebuild normally.
      redisTemplate.delete(AnalysisTaskKeys.contextOwner(contentHash));
      return null;
    }

    VideoContext localized = reusableContext(mediaFile.getFilePath(), ownerContext);
    checkpointService.saveContext(mediaFile.getId(), localized);
    telemetry.increment(traceId, "contextContentReuses", 1);
    log.info(
        "video_context_reused mediaId={} sourceMediaId={} contentHash={}",
        mediaFile.getId(),
        ownerMediaId,
        contentHash);
    return new VideoContext(localized.source(), userGoal, localized.segments());
  }

  private VideoContext buildContext(
      MediaFile mediaFile, String userGoal, String traceId, String contentHash, AnalysisMode mode) {
    taskEventService.publishAnalysis(
        mediaFile.getId(),
        userGoal,
        mode,
        TaskStatus.of(TaskStatus.State.PROCESSING, "Extracting audio and keyframes in parallel"),
        TaskStage.VIDEO_CONTEXT);
    long started = System.nanoTime();
    try {
      VideoContext context = videoContextService.build(mediaFile.getFilePath(), userGoal, traceId);
      try {
        checkpointService.saveContext(mediaFile.getId(), context);
      } catch (RuntimeException e) {
        videoContextService.deleteEvidenceFrames(context);
        throw e;
      }
      // Persist before registering ownership so every registered context is readable.
      rememberContextOwner(contentHash, mediaFile.getId());
      telemetry.stage(traceId, TaskStage.VIDEO_CONTEXT.name(), started, true);
      return context;
    } catch (RuntimeException e) {
      telemetry.stage(traceId, TaskStage.VIDEO_CONTEXT.name(), started, false);
      throw e;
    }
  }

  private Long contextOwner(String contentHash) {
    try {
      String value = redisTemplate.opsForValue().get(AnalysisTaskKeys.contextOwner(contentHash));
      return value == null ? null : Long.valueOf(value);
    } catch (NumberFormatException e) {
      redisTemplate.delete(AnalysisTaskKeys.contextOwner(contentHash));
      return null;
    } catch (RuntimeException e) {
      // Reuse is a cost optimization; fall back to normal construction on Redis failure rather than
      // failing analysis.
      log.warn("context_owner_read_failed contentHash={}", contentHash, e);
      return null;
    }
  }

  private void rememberContextOwner(String contentHash, Long mediaId) {
    try {
      redisTemplate
          .opsForValue()
          .set(
              AnalysisTaskKeys.contextOwner(contentHash),
              String.valueOf(mediaId),
              CONTEXT_OWNER_TTL);
    } catch (RuntimeException e) {
      log.warn("context_owner_write_failed contentHash={} mediaId={}", contentHash, mediaId, e);
    }
  }

  public String followUp(Long mediaId, String originalGoal, String question) {
    return followUpService.followUp(mediaId, originalGoal, question);
  }

  public String followUp(Long mediaId, String originalGoal, String question, AnalysisMode mode) {
    return followUpService.followUp(mediaId, originalGoal, question, mode);
  }

  public List<VideoEvidenceHit> searchEvidence(Long mediaId, String query) {
    return evidenceSearchService.searchEvidence(mediaId, query);
  }

  /** Legacy compatibility: store corrections under GENERAL when mode is unspecified. */
  public void stageRevision(AgentFeedback feedback) {
    stageRevision(feedback, AnalysisMode.GENERAL);
  }

  public void stageRevision(AgentFeedback feedback, AnalysisMode mode) {
    AnalysisMode resolvedMode = mode == null ? AnalysisMode.GENERAL : mode;
    AgentFeedback normalized = feedback.normalized(resolvedMode);
    checkpointService.saveFeedback(normalized);

    String goal =
        normalized.correctedGoal() == null || normalized.correctedGoal().isBlank()
            ? normalized.goal()
            : normalized.correctedGoal().trim();
    AgentState.AgentPlan correctedPlan =
        normalized.correctedTasks().isEmpty()
            ? null
            : new AgentState.AgentPlan(goal, normalized.correctedTasks());
    checkpointService.stageRevision(normalized.mediaId(), goal, resolvedMode, correctedPlan);
  }

  public String revisionGoal(AgentFeedback feedback) {
    AgentFeedback normalized = feedback.normalized();
    return normalized.correctedGoal() == null || normalized.correctedGoal().isBlank()
        ? normalized.goal()
        : normalized.correctedGoal();
  }

  public void cancelStagedRevision(Long mediaId, String goal) {
    cancelStagedRevision(mediaId, goal, AnalysisMode.GENERAL);
  }

  public void cancelStagedRevision(Long mediaId, String goal, AnalysisMode mode) {
    checkpointService.cancelStagedRevision(mediaId, goal, mode);
  }

  /** Legacy compatibility: reuse GENERAL results when mode is unspecified. */
  public boolean reuseResult(Long mediaId, Long sourceMediaId, AgentState state) {
    return reuseResult(mediaId, sourceMediaId, state, AnalysisMode.GENERAL);
  }

  public boolean reuseResult(
      Long mediaId, Long sourceMediaId, AgentState state, AnalysisMode mode) {
    MediaFile mediaFile = mediaFileMapper.selectById(mediaId);
    if (mediaFile == null) throw new IllegalArgumentException("media does not exist: " + mediaId);

    VideoContext sourceContext = checkpointService.loadContext(sourceMediaId);
    if (sourceContext == null) return false;
    VideoContext local = checkpointService.loadContext(mediaId);
    if (!mediaId.equals(sourceMediaId) && local == null) {
      checkpointService.saveContext(
          mediaId, reusableContext(mediaFile.getFilePath(), sourceContext));
    }
    if (state.plan() != null) checkpointService.savePlan(mediaId, state.goal(), mode, state.plan());
    checkpointService.saveResult(
        mediaId,
        new AgentState(state.goal(), state.plan(), state.result(), state.critique(), state.round()),
        mode);
    persistResult(mediaFile, state, (local == null ? sourceContext : local).transcriptText());
    return true;
  }

  private VideoContext reusableContext(String targetSource, VideoContext sourceContext) {
    return new VideoContext(
        targetSource,
        "",
        sourceContext.segments().stream()
            .map(
                segment ->
                    new VideoContext.VideoSegment(
                        segment.startMs(),
                        segment.endMs(),
                        segment.transcript(),
                        segment.ocrTexts(),
                        segment.evidenceFrames().isEmpty()
                            ? java.util.List.of()
                            : java.util.List.of(
                                targetSource + "#timestampMs=" + segment.startMs())))
            .toList());
  }

  private void persistResult(MediaFile mediaFile, AgentState agentState, String transcript) {
    if (agentState.result() == null)
      throw new IllegalStateException("The Agent did not generate analysis results");
    MediaFile update = new MediaFile();
    update.setId(mediaFile.getId());
    update.setAiSummary(agentState.result().toMarkdown());
    // Do not write back the stale transcript loaded before the long-running analysis.
    mediaFileMapper.updateById(update);
    // Preserve the existing analysis-to-transcript behavior without overwriting
    // a separate transcription that completed while the Agent was running.
    if (transcript != null && !transcript.isBlank()) {
      MediaFile transcriptUpdate = new MediaFile();
      transcriptUpdate.setTranscriptText(transcript);
      mediaFileMapper.update(
          transcriptUpdate,
          new UpdateWrapper<MediaFile>()
              .eq("id", mediaFile.getId())
              .and(query -> query.isNull("transcript_text").or().eq("transcript_text", "")));
    }
    mediaService.invalidateUserList(mediaFile.getUserId());
  }
}
