package com.example.server.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.example.server.dto.AnalysisMode;
import com.example.server.dto.AnalysisTaskMsg;
import com.example.server.dto.TaskStage;
import com.example.server.dto.TaskStatus;
import com.example.server.entity.FailedAnalysisTask;
import com.example.server.mapper.FailedAnalysisTaskMapper;
import com.example.server.utils.AnalysisTaskKeys;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class FailedAnalysisTaskService {

  private static final Logger log = LoggerFactory.getLogger(FailedAnalysisTaskService.class);
  private static final Duration ACTIVE_TTL = Duration.ofHours(6);
  private static final String STATUS_FAILED = "FAILED";
  private static final String STATUS_REQUEUED = "REQUEUED";

  /**
   * Poison messages may lack even mediaId; use sentinel values so they can be recorded and shown to
   * administrators.
   */
  private static final long UNKNOWN_MEDIA_ID = -1L;

  private static final Pattern BEARER_SECRET =
      Pattern.compile("(?i)(bearer\\s+)[A-Za-z0-9._~+/=-]{8,}");
  private static final Pattern NAMED_SECRET =
      Pattern.compile("(?i)((?:api[-_ ]?key|token|secret)\\s*[=:]\\s*)[^\\s,;]{8,}");
  private static final Pattern PREFIXED_SECRET = Pattern.compile("(?i)sk-[A-Za-z0-9_-]{16,}");

  private final FailedAnalysisTaskMapper taskMapper;
  private final AnalysisRuns runs;
  private final TaskEventService taskEventService;

  public FailedAnalysisTaskService(
      FailedAnalysisTaskMapper mapper, AnalysisRuns runs, TaskEventService events) {
    this.taskMapper = mapper;
    this.runs = runs;
    this.taskEventService = events;
  }

  public void record(AnalysisTaskMsg message, long attempts, Throwable error) {
    Throwable root = rootCause(error);
    FailedAnalysisTask task = new FailedAnalysisTask();
    // Ledger columns are NOT NULL, but poison messages may omit fields or exceed the goal column
    // width.
    // Fill placeholders and truncate to column widths; losing the ledger entry would prevent
    // failure investigation.
    task.setMediaId(message.getMediaId() == null ? UNKNOWN_MEDIA_ID : message.getMediaId());
    task.setAction(column(message.getAction(), "UNKNOWN", 32));
    task.setMode(column(message.getMode(), "GENERAL", 32));
    task.setContentHash(column(message.getContentHash(), "unknown", 128));
    task.setUserGoal(column(message.getUserGoal(), "(Message is missing an analysis goal)", 500));
    task.setAttemptCount((int) attempts);
    task.setErrorType(column(root.getClass().getSimpleName(), "UnknownError", 128));
    task.setErrorMessage(sanitizeError(root.getMessage()));
    task.setStatus(STATUS_FAILED);
    task.setCreatedAt(LocalDateTime.now());
    task.setUpdatedAt(LocalDateTime.now());
    taskMapper.insert(task);
  }

  /** Identify placeholder records from poison messages, which lack original replay parameters. */
  private boolean isPlaceholderRecord(FailedAnalysisTask task) {
    return task.getMediaId() == null
        || task.getMediaId() == UNKNOWN_MEDIA_ID
        || task.getUserGoal() == null
        || task.getUserGoal().isBlank()
        || "(Message is missing an analysis goal)".equals(task.getUserGoal())
        || !AnalysisTaskMsg.isSupportedAction(task.getAction());
  }

  /** Fill NOT NULL columns and truncate to their widths to prevent ledger write failures. */
  private String column(String value, String fallback, int maxLength) {
    String text = value == null || value.isBlank() ? fallback : value;
    return text.length() <= maxLength ? text : text.substring(0, maxLength);
  }

  public List<FailedAnalysisTask> latest() {
    return taskMapper.selectList(
        new QueryWrapper<FailedAnalysisTask>().orderByDesc("id").last("LIMIT 100"));
  }

  public void replay(Long id) {
    FailedAnalysisTask task = taskMapper.selectById(id);
    if (task == null) throw new NoSuchElementException("Failed task not found");
    if (!STATUS_FAILED.equals(task.getStatus())) {
      throw new IllegalArgumentException("This failed task has already been replayed");
    }
    // Poison-message records contain placeholders; replaying them would produce another invalid
    // message,
    // marking the record REQUEUED and blocking further replay. Reject it and retain FAILED instead.
    if (isPlaceholderRecord(task)) {
      throw new IllegalArgumentException(
          "This record came from an invalid task message and lacks original replay parameters");
    }

    AnalysisMode mode = AnalysisMode.fromRequest(task.getMode());
    String contentHash =
        AnalysisTaskKeys.normalizeContentHash(task.getMediaId(), task.getContentHash());
    String goalDigest = AnalysisTaskKeys.goalDigest(task.getUserGoal(), mode);
    String taskScope = AnalysisTaskKeys.mediaScope(task.getMediaId());
    String activeKey = AnalysisTaskKeys.active(taskScope, goalDigest);
    var message =
        new AnalysisTaskMsg(
            task.getMediaId(), task.getAction(), contentHash, task.getUserGoal(), mode.name());
    try {
      runs.create(activeKey, message, () -> {}, id);
    } catch (org.springframework.dao.DuplicateKeyException duplicate) {
      throw new IllegalArgumentException("The same task is already being processed");
    }
    publishReplayStatus(
        task,
        mode,
        TaskStatus.State.QUEUED,
        TaskStage.MANUAL_REPLAY,
        "An administrator is requeueing the failed task");
    runs.dispatch(message);
  }

  private void publishReplayStatus(
      FailedAnalysisTask task,
      AnalysisMode mode,
      TaskStatus.State state,
      TaskStage stage,
      String message) {
    try {
      taskEventService.publishAnalysis(
          task.getMediaId(), task.getUserGoal(), mode, TaskStatus.of(state, message), stage);
    } catch (RuntimeException eventError) {
      log.warn(
          "failed_analysis_replay_event_failed taskId={} mediaId={}",
          task.getId(),
          task.getMediaId(),
          eventError);
    }
  }

  private Throwable rootCause(Throwable error) {
    Throwable current = error;
    for (int depth = 0;
        depth < 16 && current.getCause() != null && current.getCause() != current;
        depth++) {
      current = current.getCause();
    }
    return current;
  }

  private String truncate(String value, int maxLength) {
    if (value == null || value.length() <= maxLength) return value;
    return value.substring(0, maxLength);
  }

  private String sanitizeError(String value) {
    if (value == null) return null;
    String sanitized = BEARER_SECRET.matcher(value).replaceAll("$1****");
    sanitized = NAMED_SECRET.matcher(sanitized).replaceAll("$1****");
    sanitized = PREFIXED_SECRET.matcher(sanitized).replaceAll("****");
    return truncate(sanitized, 1_000);
  }

  // A failed insert rolls the delete back. Concurrent consumers cannot record the same run twice.
  @org.springframework.transaction.annotation.Transactional
  public boolean recordAndFinish(
      AnalysisTaskMsg message,
      long attempts,
      Throwable failure,
      boolean onlyUnclaimed,
      Runnable stage) {
    if (message.getRunId() != null && !runs.removeFailed(message.getRunId(), onlyUnclaimed))
      return false;
    record(message, attempts, failure);
    stage.run();
    return true;
  }
}
