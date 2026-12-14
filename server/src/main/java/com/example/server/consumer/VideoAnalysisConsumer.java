package com.example.server.consumer;

import com.example.server.dto.AgentState;
import com.example.server.dto.AnalysisMode;
import com.example.server.dto.AnalysisTaskMsg;
import com.example.server.dto.TaskStage;
import com.example.server.dto.TaskStatus;
import com.example.server.service.AgentCheckpointService;
import com.example.server.service.AgentExecutionBudget;
import com.example.server.service.AgentLoopService;
import com.example.server.service.AiService;
import com.example.server.service.FailedAnalysisTaskService;
import com.example.server.service.MediaService;
import com.example.server.service.TaskEventService;
import com.example.server.utils.AnalysisTaskKeys;
import java.time.Duration;
import java.util.NoSuchElementException;
import java.util.concurrent.TimeUnit;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.apache.rocketmq.spring.core.RocketMQPushConsumerLifecycleListener;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

@Component
@RocketMQMessageListener(
    topic = "${rocketmq.topic.video-analysis:video-analysis-topic}",
    consumerGroup = "${rocketmq.consumer.group:video-analysis-group}",
    // maxReconsumeTimes counts redeliveries: two retries mean at most three deliveries, matching
    // MAX_DELIVERY_ATTEMPTS below. Without it, exceptions before Redis counting would bypass
    // the application limit and trigger the broker default of 16 redundant redeliveries.
    //
    // Worker concurrency is configured together in prepareStart before the consumer starts.
    maxReconsumeTimes = 2)
public class VideoAnalysisConsumer
    implements RocketMQListener<AnalysisTaskMsg>, RocketMQPushConsumerLifecycleListener {

  private static final Logger log = LoggerFactory.getLogger(VideoAnalysisConsumer.class);

  /** Application delivery limit; keep aligned with maxReconsumeTimes in the annotation. */
  private static final int MAX_DELIVERY_ATTEMPTS = 3;

  private static final long CONTENT_LOCK_MAX_MS = TimeUnit.SECONDS.toMillis(30);
  private static final Duration ACTIVE_TTL = Duration.ofHours(6);

  /** Maximum cause-chain depth, guarding against self-referential exceptions. */
  private static final int MAX_CAUSE_DEPTH = 16;

  private final com.example.server.service.AnalysisRuns runs;
  private final AiService aiService;
  private final RedissonClient redissonClient;
  private final StringRedisTemplate redisTemplate;
  private final AgentCheckpointService checkpointService;
  private final RocketMQTemplate rocketMQTemplate;
  private final FailedAnalysisTaskService failedTaskService;
  private final MediaService mediaService;
  private final TaskEventService taskEventService;
  private final String deadLetterTopic;
  private final int workerConcurrency;

  public VideoAnalysisConsumer(
      com.example.server.service.AnalysisRuns runs,
      AiService aiService,
      RedissonClient redissonClient,
      StringRedisTemplate redisTemplate,
      AgentCheckpointService checkpointService,
      RocketMQTemplate rocketMQTemplate,
      FailedAnalysisTaskService failedTaskService,
      MediaService mediaService,
      TaskEventService taskEventService,
      @Value("${rocketmq.topic.video-analysis-dead:video-analysis-dead-topic}")
          String deadLetterTopic,
      @Value("${rocketmq.consumer.concurrency:2}") int workerConcurrency) {
    if (workerConcurrency < 1)
      throw new IllegalArgumentException("Worker concurrency must be positive");
    this.runs = runs;
    this.aiService = aiService;
    this.redissonClient = redissonClient;
    this.redisTemplate = redisTemplate;
    this.checkpointService = checkpointService;
    this.rocketMQTemplate = rocketMQTemplate;
    this.failedTaskService = failedTaskService;
    this.mediaService = mediaService;
    this.taskEventService = taskEventService;
    this.deadLetterTopic = deadLetterTopic;
    this.workerConcurrency = workerConcurrency;
  }

  @Override
  public void prepareStart(DefaultMQPushConsumer consumer) {
    consumer.setConsumeThreadMin(workerConcurrency);
    consumer.setConsumeThreadMax(workerConcurrency);
  }

  @Override
  public void onMessage(AnalysisTaskMsg msg) {
    try (var scope =
        new com.example.server.config.TraceScope(
            msg == null ? null : msg.getTraceparent(), "analysis.consume")) {
      consume(msg);
    }
  }

  private void consume(AnalysisTaskMsg msg) {
    String rejection = rejectionReason(msg);
    if (rejection != null) {
      discardPoisonMessage(msg, rejection);
      return;
    }
    Long mediaId = msg.getMediaId();
    // Include mode in task identity to match dispatch and checkpoint keys;
    // otherwise identical goals in different modes would share keys.
    AnalysisMode mode = AnalysisMode.fromNullable(msg.getMode());
    String contentHash = AnalysisTaskKeys.normalizeContentHash(mediaId, msg.getContentHash());
    String goalDigest = AnalysisTaskKeys.goalDigest(msg.getUserGoal(), mode);
    String taskScope = AnalysisTaskKeys.mediaScope(mediaId);
    String lockKey = AnalysisTaskKeys.lock(taskScope, goalDigest);
    String activeKey = AnalysisTaskKeys.active(taskScope, goalDigest);
    String completedKey = AnalysisTaskKeys.completed(taskScope, goalDigest);
    String attemptsKey = AnalysisTaskKeys.attempts(taskScope, goalDigest);
    RLock lock = redissonClient.getLock(lockKey);
    RLock contentLock =
        !msg.isRevision() && !taskScope.equals(contentHash)
            ? redissonClient.getLock(AnalysisTaskKeys.lock(contentHash, goalDigest))
            : null;
    boolean acquired = false;
    boolean contentAcquired = false;
    boolean retainRun = false;
    long attempt = 0;
    try {
      acquired = lock.tryLock();
      if (!acquired) {
        log.info("video_analysis_skipped mediaId={} acquired={}", mediaId, acquired);
        return;
      }
      if (msg.getRunId() != null) {
        attempt = runs.begin(activeKey, msg.getRunId());
        if (attempt == 0) return;
      } else {
        if (runs.active(activeKey)) return;
        Long count = redisTemplate.opsForValue().increment(attemptsKey);
        attempt = count == null ? 1 : count;
        redisTemplate.expire(attemptsKey, ACTIVE_TTL);
      }
      if (!mediaService.exists(mediaId)) return;
      if (attempt > MAX_DELIVERY_ATTEMPTS)
        throw new IllegalStateException("Execution attempt limit reached");
      if (contentLock != null) {
        long beforeWait = remainingTaskMillis(msg);
        contentAcquired =
            contentLock.tryLock(Math.min(CONTENT_LOCK_MAX_MS, beforeWait), TimeUnit.MILLISECONDS);
        if (!contentAcquired && beforeWait <= CONTENT_LOCK_MAX_MS)
          throw new AgentExecutionBudget.DeadlineExceededException(
              "Task budget exhausted while waiting for shared content");
        remainingTaskMillis(msg);
        if (!contentAcquired)
          throw new IllegalStateException("Timed out waiting for shared content");
      }
      taskEventService.publishAnalysis(
          mediaId,
          msg.getUserGoal(),
          mode,
          TaskStatus.of(TaskStatus.State.PROCESSING, "Video analysis task started"),
          TaskStage.CONSUMING);
      if (msg.isRevision()) {
        if (!checkpointService.beginStagedRevision(mediaId, msg.getUserGoal(), mode)) {
          // The revision marker is removed after success. A broker redelivery after
          // that point must acknowledge the saved result instead of retrying forever.
          AgentState completed = checkpointService.loadResult(mediaId, msg.getUserGoal(), mode);
          if (completed != null && completed.result() != null) {
            taskEventService.publishAnalysis(
                mediaId,
                msg.getUserGoal(),
                mode,
                TaskStatus.completed(completed),
                TaskStage.COMPLETED);
            return;
          }
          throw new IllegalStateException(
              "Revision state is missing; waiting for message queue retry");
        }
        redisTemplate.delete(completedKey);
      } else {
        String completedMediaId = redisTemplate.opsForValue().get(completedKey);
        if (completedMediaId != null) {
          Long sourceMediaId = parseMediaId(completedMediaId, completedKey);
          AgentState reusable =
              sourceMediaId == null
                  ? null
                  : checkpointService.loadResult(sourceMediaId, msg.getUserGoal(), mode);
          if (reusable != null
              && reusable.result() != null
              && aiService.reuseResult(mediaId, sourceMediaId, reusable, mode)) {
            taskEventService.publishAnalysis(
                mediaId,
                msg.getUserGoal(),
                mode,
                TaskStatus.completed(reusable),
                TaskStage.COMPLETED_REUSED);
            log.info("video_analysis_reused mediaId={} sourceMediaId={}", mediaId, sourceMediaId);
            return;
          }
          redisTemplate.delete(completedKey);
        }
      }
      saveStage(mediaId, msg.getUserGoal(), mode, TaskStage.CONSUMING);
      try (var budget = AgentExecutionBudget.open(remainingTaskMillis(msg))) {
        aiService.asyncAnalyze(mediaId, msg.getUserGoal(), mode);
      }

      if (!mediaService.exists(mediaId)) {
        mediaService.purgeRuntimeArtifacts(mediaId);
        log.info("video_analysis_cleanup_after_media_deleted mediaId={}", mediaId);
        return;
      }

      AgentState completed = checkpointService.loadResult(mediaId, msg.getUserGoal(), mode);
      if (completed == null || completed.result() == null)
        throw new IllegalStateException("Analysis finished but the result was not persisted");
      if (msg.isRevision())
        checkpointService.completeStagedRevision(mediaId, msg.getUserGoal(), mode);
      redisTemplate.opsForValue().set(completedKey, String.valueOf(mediaId), Duration.ofDays(7));
      {
        taskEventService.publishAnalysis(
            mediaId, msg.getUserGoal(), mode, TaskStatus.completed(completed), TaskStage.COMPLETED);
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      retainRun = true;
      throw new IllegalStateException(
          "Interrupted while waiting for shared analysis results; retry through the message queue",
          e);
    } catch (AgentLoopService.BudgetExceededException
        | AgentExecutionBudget.DeadlineExceededException e) {
      retainRun = true;
      if (!failedTaskService.recordAndFinish(
          msg,
          attempt,
          e,
          false,
          () ->
              checkpointService.saveStage(
                  mediaId, msg.getUserGoal(), mode, TaskStage.BUDGET_EXHAUSTED))) return;
      retainRun = msg.getRunId() != null;
      taskEventService.publishAnalysis(
          mediaId,
          msg.getUserGoal(),
          mode,
          TaskStatus.of(TaskStatus.State.FAILED, e.getMessage()),
          TaskStage.BUDGET_EXHAUSTED);
      log.warn("video_analysis_budget_exhausted mediaId={} reason={}", mediaId, e.getMessage());
      return;
    } catch (Exception e) {
      // Invalid parameters, missing resources, and access denial cannot recover through redelivery.
      // Record failure
      // instead of wasting two additional full ASR + LLM runs.
      boolean permanent = isPermanentFailure(e);
      if (!permanent && acquired && attempt > 0 && attempt < MAX_DELIVERY_ATTEMPTS) {
        // Keep active during retries so the frontend does not assume completion and submit
        // duplicate work.
        retainRun = true;
        if (msg.getRunId() == null) redisTemplate.expire(activeKey, ACTIVE_TTL);
        com.example.server.service.OperationCounter.RETRIES.increment();
        saveStage(mediaId, msg.getUserGoal(), mode, TaskStage.RETRYING);
        taskEventService.publishAnalysis(
            mediaId,
            msg.getUserGoal(),
            mode,
            TaskStatus.of(
                TaskStatus.State.PROCESSING, "Execution failed. Waiting for message queue retry"),
            TaskStage.RETRYING);
        log.warn("video_analysis_retry_scheduled mediaId={} attempt={}", mediaId, attempt, e);
        throw new IllegalStateException(
            "Video analysis consumption failed; retry through RocketMQ", e);
      }
      if (acquired && (permanent || attempt >= MAX_DELIVERY_ATTEMPTS)) {
        try {
          // The DB ledger is authoritative even if the optional dead-letter copy fails.
          retainRun = true;
          if (!failedTaskService.recordAndFinish(
              msg,
              attempt,
              e,
              false,
              () ->
                  checkpointService.saveStage(
                      mediaId, msg.getUserGoal(), mode, TaskStage.DEAD_LETTERED))) return;
          retainRun = msg.getRunId() != null;
          try {
            rocketMQTemplate.convertAndSend(deadLetterTopic, msg);
          } catch (RuntimeException unavailable) {
            com.example.server.service.OperationCounter.DEAD_COPY_ERRORS.increment();
            log.warn("dead_letter_copy_unavailable mediaId={}", mediaId, unavailable);
          }
          taskEventService.publishAnalysis(
              mediaId,
              msg.getUserGoal(),
              mode,
              TaskStatus.of(
                  TaskStatus.State.FAILED, "Analysis failed and entered the manual review queue"),
              TaskStage.DEAD_LETTERED);
          log.error(
              "video_analysis_dead_lettered mediaId={} attempts={} permanent={}",
              mediaId,
              attempt,
              permanent,
              e);
          return;
        } catch (RuntimeException deadLetterError) {
          retainRun = true;
          deadLetterError.addSuppressed(e);
          log.error(
              "video_analysis_failure_persistence_failed mediaId={}", mediaId, deadLetterError);
          throw deadLetterError;
        }
      }
      log.error("video_analysis_consume_failed mediaId={}", mediaId, e);
      throw new IllegalStateException("Video analysis consumption failed", e);
    } finally {
      if (acquired) {
        try {
          if (!retainRun && attempt > 0) {
            if (msg.getRunId() != null) runs.finish(msg.getRunId());
            else redisTemplate.delete(java.util.List.of(activeKey, attemptsKey));
          }
        } catch (RuntimeException cleanupError) {
          // A transient cache failure must not skip unlock: the watchdog would keep
          // renewing this lock and prevent later consumers from making progress.
          log.warn("video_analysis_active_cleanup_failed mediaId={}", mediaId, cleanupError);
        } finally {
          try {
            if (contentAcquired && contentLock.isHeldByCurrentThread()) contentLock.unlock();
          } finally {
            if (lock.isHeldByCurrentThread()) lock.unlock();
          }
        }
      }
    }
  }

  /** Structural validation: return the rejection reason, or null when valid. */
  private String rejectionReason(AnalysisTaskMsg msg) {
    if (msg == null) return "Empty message body";
    if (msg.getMediaId() == null) return "Missing mediaId";
    if (msg.getUserGoal() == null || msg.getUserGoal().isBlank()) return "Missing analysis goal";
    try {
      AnalysisMode.fromRequest(msg.getMode());
    } catch (IllegalArgumentException e) {
      return "Unknown analysis mode";
    }
    if (!msg.hasSupportedAction()) return "Unsupported action=" + msg.getAction();
    return null;
  }

  /**
   * Handle poison messages: structurally invalid messages cannot recover through retries. Record
   * them and copy them to the failure topic, then return normally (ACK). Previously validation
   * threw before catch or finally, causing default broker retries without ledger entries, task
   * events, or useful logs.
   *
   * <p>ACK requires at least one traceable record: either the ledger or failure topic must succeed.
   * If both fail, reject ACK to prevent silent, untraceable loss.
   */
  private void discardPoisonMessage(AnalysisTaskMsg msg, String reason) {
    log.error("video_analysis_poison_message reason={} payload={}", reason, describe(msg));
    if (msg == null) return;

    IllegalArgumentException error =
        new IllegalArgumentException("invalid video analysis message: " + reason);
    boolean recorded = false;
    boolean deadLettered = false;
    try {
      failedTaskService.record(msg, 0, error);
      recorded = true;
    } catch (RuntimeException recordError) {
      log.error("poison_message_record_failed payload={}", describe(msg), recordError);
    }
    try {
      rocketMQTemplate.convertAndSend(deadLetterTopic, msg);
      deadLettered = true;
    } catch (RuntimeException dispatchError) {
      log.error("poison_message_dead_letter_failed payload={}", describe(msg), dispatchError);
    }

    if (!recorded && !deadLettered) {
      // If both the ledger and failure topic are unavailable (for example, DB and broker fail
      // together), ACK would lose the message:
      // neither storage path could recover it. Reject ACK and let RocketMQ redeliver
      // after dependencies recover. Retain the idempotency key so the user still sees a running
      // task.
      throw new IllegalStateException(
          "Cannot record poison message: failure ledger and topic are unavailable; refusing ACK to prevent message loss",
          error);
    }
    if (msg.getRunId() != null) runs.finish(msg.getRunId());
    else releasePoisonTaskState(msg);
  }

  /**
   * Poison messages return before try/finally, so cleanup must happen here. Otherwise activeKey
   * survives for six hours and subsequent submissions are always DUPLICATE, while the frontend
   * never receives a terminal event. If required key fields are missing, only logging is possible.
   */
  private void releasePoisonTaskState(AnalysisTaskMsg msg) {
    if (msg.getMediaId() == null || msg.getUserGoal() == null || msg.getUserGoal().isBlank()) {
      return;
    }
    try {
      AnalysisMode mode = AnalysisMode.fromNullable(msg.getMode());
      String taskScope = AnalysisTaskKeys.mediaScope(msg.getMediaId());
      String goalDigest = AnalysisTaskKeys.goalDigest(msg.getUserGoal(), mode);
      redisTemplate.delete(
          java.util.List.of(
              AnalysisTaskKeys.active(taskScope, goalDigest),
              AnalysisTaskKeys.attempts(taskScope, goalDigest)));
      saveStage(msg.getMediaId(), msg.getUserGoal(), mode, TaskStage.DEAD_LETTERED);
      taskEventService.publishAnalysis(
          msg.getMediaId(),
          msg.getUserGoal(),
          mode,
          TaskStatus.of(TaskStatus.State.FAILED, "Invalid task message. Task terminated"),
          TaskStage.DEAD_LETTERED);
    } catch (RuntimeException e) {
      log.warn("poison_message_state_release_failed payload={}", describe(msg), e);
    }
  }

  /**
   * Log only a message summary, keeping full goals and potentially sensitive user content out of
   * logs.
   */
  private String describe(AnalysisTaskMsg msg) {
    if (msg == null) return "null";
    return "mediaId="
        + msg.getMediaId()
        + " action="
        + msg.getAction()
        + " contentHash="
        + msg.getContentHash()
        + " goalLength="
        + (msg.getUserGoal() == null ? 0 : msg.getUserGoal().length());
  }

  private static long remainingTaskMillis(AnalysisTaskMsg msg) {
    if (msg.getDeadlineEpochMs() <= 0) return TimeUnit.MINUTES.toMillis(75);
    long left = msg.getDeadlineEpochMs() - System.currentTimeMillis();
    if (left <= 0)
      throw new AgentExecutionBudget.DeadlineExceededException(
          "Task exceeded the total time limit");
    return left;
  }

  /**
   * Identify failures that cannot succeed through redelivery. Traverse causes because AiService /
   * VideoContextService / SegmentedTranscriptionService wrap root causes in IllegalStateException;
   * the outermost type alone is insufficient.
   */
  private boolean isPermanentFailure(Throwable error) {
    Throwable current = error;
    for (int depth = 0; current != null && depth < MAX_CAUSE_DEPTH; depth++) {
      // Include NumberFormatException: malformed data causes a deterministic failure and redelivery
      // sees the same data,
      // so treat it as permanent rather than expecting recovery.
      if (current instanceof IllegalArgumentException
          || current instanceof SecurityException
          || current instanceof NoSuchElementException) {
        return true;
      }
      if (current.getCause() == current) break;
      current = current.getCause();
    }
    return false;
  }

  private Long parseMediaId(String value, String completedKey) {
    try {
      return Long.valueOf(value);
    } catch (NumberFormatException e) {
      redisTemplate.delete(completedKey);
      log.warn("invalid_completed_media_reference key={} value={}", completedKey, value);
      return null;
    }
  }

  private void saveStage(Long mediaId, String goal, AnalysisMode mode, TaskStage stage) {
    try {
      checkpointService.saveStage(mediaId, goal, mode, stage);
    } catch (RuntimeException e) {
      log.warn("analysis_stage_checkpoint_failed mediaId={} stage={}", mediaId, stage, e);
    }
  }
}
