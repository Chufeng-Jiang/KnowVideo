package com.example.server.service;

import com.example.server.dto.AgentFeedback;
import com.example.server.dto.AgentState;
import com.example.server.dto.AnalysisMode;
import com.example.server.dto.TaskStage;
import com.example.server.dto.VideoChunk;
import com.example.server.dto.VideoContext;
import com.example.server.repository.AgentCheckpointRepository;
import com.example.server.utils.AnalysisTaskKeys;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Expose only Agent-domain plan, context, Critic, and result checkpoints.
 *
 * <p>Goal-level checkpoint keys are (mediaId, goalDigest(goal, mode)). Every goal-level method has
 * an overload with {@link AnalysisMode} and and one without it (default GENERAL). The former
 * separates modes; the latter preserves byte-identical legacy keys. Context, chunks, and feedback
 * use mediaId (content level), independent of mode.
 */
@Service
public class AgentCheckpointService {

  private static final Logger log = LoggerFactory.getLogger(AgentCheckpointService.class);

  private final StringRedisTemplate redisTemplate;
  private final MediaCheckpointService mediaCheckpoints;
  private final AgentFeedbackService feedbackService;
  private final AgentCheckpointRepository checkpointRepository;

  public AgentCheckpointService(
      StringRedisTemplate redisTemplate,
      AgentCheckpointRepository checkpointRepository,
      MediaCheckpointService mediaCheckpoints,
      AgentFeedbackService feedbackService) {
    this.redisTemplate = redisTemplate;
    this.mediaCheckpoints = mediaCheckpoints;
    this.feedbackService = feedbackService;
    this.checkpointRepository = checkpointRepository;
  }

  public VideoContext loadContext(Long mediaId) {
    return mediaCheckpoints.loadContext(mediaId);
  }

  public AgentState loadResult(Long mediaId, String goal) {
    return loadResult(mediaId, goal, AnalysisMode.GENERAL);
  }

  public AgentState loadResult(Long mediaId, String goal, AnalysisMode mode) {
    return checkpointRepository.read(
        mediaId,
        goalCheckpoint(goal, mode, "result"),
        goalKey(mediaId, goal, mode),
        "result",
        AgentState.class);
  }

  public AgentState.AgentPlan loadPlan(Long mediaId, String goal) {
    return loadPlan(mediaId, goal, AnalysisMode.GENERAL);
  }

  public AgentState.AgentPlan loadPlan(Long mediaId, String goal, AnalysisMode mode) {
    return checkpointRepository.read(
        mediaId,
        goalCheckpoint(goal, mode, "plan"),
        goalKey(mediaId, goal, mode),
        "plan",
        AgentState.AgentPlan.class);
  }

  public AgentState loadCriticState(Long mediaId, String goal) {
    return loadCriticState(mediaId, goal, AnalysisMode.GENERAL);
  }

  public AgentState loadCriticState(Long mediaId, String goal, AnalysisMode mode) {
    return checkpointRepository.read(
        mediaId,
        goalCheckpoint(goal, mode, "criticState"),
        goalKey(mediaId, goal, mode),
        "criticState",
        AgentState.class);
  }

  public TaskStage loadStage(Long mediaId, String goal) {
    return loadStage(mediaId, goal, AnalysisMode.GENERAL);
  }

  public TaskStage loadStage(Long mediaId, String goal, AnalysisMode mode) {
    return checkpointRepository.readStage(
        mediaId, goalCheckpoint(goal, mode, "stage"), goalKey(mediaId, goal, mode));
  }

  public void saveStage(Long mediaId, String goal, TaskStage stage) {
    saveStage(mediaId, goal, AnalysisMode.GENERAL, stage);
  }

  public void saveStage(Long mediaId, String goal, AnalysisMode mode, TaskStage stage) {
    String key = goalKey(mediaId, goal, mode);
    checkpointRepository.writeStage(mediaId, goalCheckpoint(goal, mode, "stage"), key, stage);
    rememberGoalKey(mediaId, key);
  }

  void configureChunkSchema(String model, String revision) {
    mediaCheckpoints.configureChunkSchema(model, revision);
  }

  public List<VideoChunk> loadChunks(Long mediaId) {
    return mediaCheckpoints.loadChunks(mediaId);
  }

  public VideoChunk loadChunkProgress(Long mediaId, long startMs) {
    return mediaCheckpoints.loadChunkProgress(mediaId, startMs);
  }

  public void saveChunkProgress(Long mediaId, VideoChunk chunk) {
    mediaCheckpoints.saveChunkProgress(mediaId, chunk);
  }

  public void clearChunkProgress(Long mediaId) {
    mediaCheckpoints.clearChunkProgress(mediaId);
  }

  public void saveContext(Long mediaId, VideoContext context) {
    mediaCheckpoints.saveContext(mediaId, context);
  }

  String pendingVectorKey() {
    return mediaCheckpoints.pendingVectorKey();
  }

  @Transactional
  public void saveChunks(Long mediaId, List<VideoChunk> chunks) {
    mediaCheckpoints.saveChunks(mediaId, chunks);
  }

  public void saveResult(Long mediaId, AgentState state) {
    saveResult(mediaId, state, AnalysisMode.GENERAL);
  }

  public void saveResult(Long mediaId, AgentState state, AnalysisMode mode) {
    TaskStage stage =
        state.critique() != null && state.critique().passed()
            ? TaskStage.ANALYSIS_COMPLETED
            : TaskStage.ANALYSIS_COMPLETED_WITH_WARNINGS;
    String key = goalKey(mediaId, state.goal(), mode);
    checkpointRepository.write(
        mediaId,
        goalCheckpoint(state.goal(), mode, "result"),
        goalCheckpoint(state.goal(), mode, "stage"),
        key,
        "result",
        stage,
        state);
    rememberGoalKey(mediaId, key);
  }

  public void savePlan(Long mediaId, String goal, AgentState.AgentPlan plan) {
    savePlan(mediaId, goal, AnalysisMode.GENERAL, plan);
  }

  public void savePlan(Long mediaId, String goal, AnalysisMode mode, AgentState.AgentPlan plan) {
    String key = goalKey(mediaId, goal, mode);
    checkpointRepository.write(
        mediaId,
        goalCheckpoint(goal, mode, "plan"),
        goalCheckpoint(goal, mode, "stage"),
        key,
        "plan",
        TaskStage.PLAN_COMPLETED,
        plan);
    rememberGoalKey(mediaId, key);
  }

  public void saveCriticState(Long mediaId, AgentState state) {
    saveCriticState(mediaId, state, AnalysisMode.GENERAL);
  }

  public void saveCriticState(Long mediaId, AgentState state, AnalysisMode mode) {
    TaskStage stage =
        state.critique() != null && state.critique().passed()
            ? TaskStage.CRITIC_PASSED
            : TaskStage.CRITIC_RETRY_REQUIRED;
    String key = goalKey(mediaId, state.goal(), mode);
    checkpointRepository.write(
        mediaId,
        goalCheckpoint(state.goal(), mode, "criticState"),
        goalCheckpoint(state.goal(), mode, "stage"),
        key,
        "criticState",
        stage,
        state);
    rememberGoalKey(mediaId, key);
  }

  public void saveExecutionState(Long mediaId, AgentState state) {
    saveExecutionState(mediaId, state, AnalysisMode.GENERAL);
  }

  public void saveExecutionState(Long mediaId, AgentState state, AnalysisMode mode) {
    String key = goalKey(mediaId, state.goal(), mode);
    checkpointRepository.write(
        mediaId,
        goalCheckpoint(state.goal(), mode, "criticState"),
        goalCheckpoint(state.goal(), mode, "stage"),
        key,
        "criticState",
        TaskStage.EXECUTOR_COMPLETED,
        state);
    rememberGoalKey(mediaId, key);
  }

  public void stageRevision(Long mediaId, String goal, AgentState.AgentPlan plan) {
    stageRevision(mediaId, goal, AnalysisMode.GENERAL, plan);
  }

  public void stageRevision(
      Long mediaId, String goal, AnalysisMode mode, AgentState.AgentPlan plan) {
    String key = revisionKey(mediaId, goal, mode);
    checkpointRepository.writeStandalone(
        mediaId,
        revisionCheckpoint(goal, mode),
        key,
        "revision",
        TaskStage.REVISION_PENDING,
        new RevisionCheckpoint(plan, false));
    rememberGoalKey(mediaId, key);
  }

  public boolean beginStagedRevision(Long mediaId, String goal) {
    return beginStagedRevision(mediaId, goal, AnalysisMode.GENERAL);
  }

  public boolean isRevisionPending(Long mediaId, String goal, AnalysisMode mode) {
    RevisionCheckpoint revision =
        checkpointRepository.read(
            mediaId,
            revisionCheckpoint(goal, mode),
            revisionKey(mediaId, goal, mode),
            "revision",
            RevisionCheckpoint.class);
    return revision != null && !revision.applied();
  }

  @Transactional
  public boolean beginStagedRevision(Long mediaId, String goal, AnalysisMode mode) {
    String key = revisionKey(mediaId, goal, mode);
    RevisionCheckpoint revision =
        checkpointRepository.read(
            mediaId, revisionCheckpoint(goal, mode), key, "revision", RevisionCheckpoint.class);
    if (revision == null) return false;
    if (revision.applied()) return true;

    AgentState prior = loadResult(mediaId, goal, mode);
    if (prior != null && prior.result() != null) {
      String archive = key + ":previous";
      checkpointRepository.writeStandalone(
          mediaId,
          "previous:" + AnalysisTaskKeys.goalDigest(goal, mode),
          archive,
          "previous",
          TaskStage.COMPLETED,
          prior);
      rememberGoalKey(mediaId, archive);
    }
    checkpointRepository.deleteByPrefix(mediaId, goalCheckpoint(goal, mode, ""));
    redisTemplate.delete(goalKey(mediaId, goal, mode));
    if (revision.plan() != null) savePlan(mediaId, goal, mode, revision.plan());
    checkpointRepository.writeStandalone(
        mediaId,
        revisionCheckpoint(goal, mode),
        key,
        "revision",
        TaskStage.REVISION_APPLIED,
        new RevisionCheckpoint(revision.plan(), true));
    return true;
  }

  public void completeStagedRevision(Long mediaId, String goal, AnalysisMode mode) {
    checkpointRepository.delete(
        mediaId, revisionCheckpoint(goal, mode), revisionKey(mediaId, goal, mode));
  }

  public void cancelStagedRevision(Long mediaId, String goal) {
    cancelStagedRevision(mediaId, goal, AnalysisMode.GENERAL);
  }

  public void cancelStagedRevision(Long mediaId, String goal, AnalysisMode mode) {
    checkpointRepository.delete(
        mediaId, revisionCheckpoint(goal, mode), revisionKey(mediaId, goal, mode));
  }

  public void saveFeedback(AgentFeedback feedback) {
    feedbackService.saveFeedback(feedback);
  }

  public List<AgentFeedback> loadFeedback(Long mediaId) {
    return feedbackService.loadFeedback(mediaId);
  }

  public void saveFailure(Long mediaId, String goal, TaskStage failedStage, Exception error) {
    saveFailure(mediaId, goal, AnalysisMode.GENERAL, failedStage, error);
  }

  public void saveFailure(
      Long mediaId, String goal, AnalysisMode mode, TaskStage failedStage, Exception error) {
    String key = goalKey(mediaId, goal, mode);
    checkpointRepository.writeStage(
        mediaId, goalCheckpoint(goal, mode, "stage"), key, TaskStage.FAILED);
    checkpointRepository.writeStandalone(
        mediaId,
        goalCheckpoint(goal, mode, "failure"),
        key,
        "failure",
        TaskStage.FAILED,
        java.util.Map.of("stage", failedStage.name(), "type", error.getClass().getSimpleName()));
    rememberGoalKey(mediaId, key);
  }

  public void deleteMedia(Long mediaId) {
    checkpointRepository.deleteByMediaId(mediaId);
    try {
      Set<String> goalKeys = redisTemplate.opsForSet().members(goalIndexKey(mediaId));
      List<String> keys = new ArrayList<>();
      keys.add(checkpointKey(mediaId));
      keys.add(AgentFeedbackService.feedbackKey(mediaId));
      String history = "followup:index:" + mediaId;
      Set<String> related = redisTemplate.opsForSet().members(history);
      if (related != null) keys.addAll(related);
      keys.add(history);
      keys.add(goalIndexKey(mediaId));
      if (goalKeys != null) keys.addAll(goalKeys);
      redisTemplate.delete(keys);
    } catch (RuntimeException e) {
      log.warn("agent_checkpoint_cache_cleanup_failed mediaId={}", mediaId, e);
    }
  }

  private void rememberGoalKey(Long mediaId, String key) {
    try {
      redisTemplate.opsForSet().add(goalIndexKey(mediaId), key);
      redisTemplate.expire(goalIndexKey(mediaId), Duration.ofDays(7));
    } catch (RuntimeException e) {
      log.warn("agent_checkpoint_index_write_failed mediaId={} key={}", mediaId, key, e);
    }
  }

  private String checkpointKey(Long mediaId) {
    return "agent:checkpoint:" + mediaId;
  }

  private String goalKey(Long mediaId, String goal, AnalysisMode mode) {
    return checkpointKey(mediaId) + ":goal:" + AnalysisTaskKeys.goalDigest(goal, mode);
  }

  private String revisionKey(Long mediaId, String goal, AnalysisMode mode) {
    return goalKey(mediaId, goal, mode) + ":revision";
  }

  private String revisionCheckpoint(String goal, AnalysisMode mode) {
    return "revision:" + AnalysisTaskKeys.goalDigest(goal, mode);
  }

  private String goalIndexKey(Long mediaId) {
    return checkpointKey(mediaId) + ":goals";
  }

  private String goalCheckpoint(String goal, AnalysisMode mode, String field) {
    return "goal:" + AnalysisTaskKeys.goalDigest(goal, mode) + ":" + field;
  }

  private record RevisionCheckpoint(AgentState.AgentPlan plan, boolean applied) {}

  public AgentState previous(Long mediaId, String goal, AnalysisMode mode) {
    return checkpointRepository.read(
        mediaId,
        "previous:" + AnalysisTaskKeys.goalDigest(goal, mode),
        revisionKey(mediaId, goal, mode) + ":previous",
        "previous",
        AgentState.class);
  }
}
