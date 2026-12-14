package com.example.server.service;

import com.example.server.dto.AgentState;
import com.example.server.dto.AnalysisMode;
import com.example.server.dto.TaskStage;
import com.example.server.dto.TaskStatus;
import org.springframework.stereotype.Service;

@Service
public class AnalysisStatusService {

  private final AgentCheckpointService checkpointService;
  private final AnalysisDispatchService dispatchService;

  public AnalysisStatusService(
      AgentCheckpointService checkpointService, AnalysisDispatchService dispatchService) {
    this.checkpointService = checkpointService;
    this.dispatchService = dispatchService;
  }

  public TaskStatus current(Long mediaId, String goal) {
    return current(mediaId, goal, AnalysisMode.GENERAL);
  }

  public TaskStatus current(Long mediaId, String goal, AnalysisMode mode) {
    // The last successful result is retained until the worker applies a revision.
    // It must not terminate the new revision's SSE stream while that revision is queued.
    boolean active;
    try {
      active = dispatchService.isActive(mediaId, goal, mode);
    } catch (RuntimeException stateError) {
      // Keep completed results readable during cache outages without completing a pending revision.
      if (!checkpointService.isRevisionPending(mediaId, goal, mode)) {
        AgentState saved = checkpointService.loadResult(mediaId, goal, mode);
        if (saved != null && saved.result() != null) return TaskStatus.completed(saved);
      }
      throw stateError;
    }
    if (active && checkpointService.isRevisionPending(mediaId, goal, mode)) {
      return TaskStatus.of(
          TaskStatus.State.QUEUED, "Revision queued. Waiting to execute the new plan");
    }
    AgentState result = checkpointService.loadResult(mediaId, goal, mode);
    if (result != null && result.result() != null) {
      return TaskStatus.completed(result);
    }

    TaskStage stage = checkpointService.loadStage(mediaId, goal, mode);
    if (active) {
      TaskStatus.State state =
          stage == null || stage == TaskStage.QUEUED
              ? TaskStatus.State.QUEUED
              : TaskStatus.State.PROCESSING;
      return TaskStatus.of(state, statusMessage(stage));
    }
    if (stage == TaskStage.DISPATCH_FAILED)
      return TaskStatus.of(TaskStatus.State.FAILED, "Task submission failed, please retry");
    if (stage == TaskStage.BUDGET_EXHAUSTED) {
      return failed(
          mediaId, goal, mode, "Agent reached the task budget. Adjust your goal and try again");
    }
    if (stage == TaskStage.FAILED || stage == TaskStage.DEAD_LETTERED) {
      return failed(mediaId, goal, mode, "Analysis failed. Please try again later");
    }
    return TaskStatus.of(TaskStatus.State.NOT_STARTED, "No analysis task submitted yet");
  }

  public TaskStage stage(Long mediaId, String goal) {
    return stage(mediaId, goal, AnalysisMode.GENERAL);
  }

  public TaskStage stage(Long mediaId, String goal, AnalysisMode mode) {
    return checkpointService.loadStage(mediaId, goal, mode);
  }

  private String statusMessage(TaskStage stage) {
    if (stage == null || stage == TaskStage.QUEUED) return "Task queued";
    return switch (stage) {
      case VIDEO_CONTEXT, CONTEXT_COMPLETED -> "Parsing video audio and keyframes";
      case CHUNKS_COMPLETED -> "Retrieving video evidence relevant to the goal";
      case PLAN_COMPLETED -> "Planner completed task decomposition";
      case EXECUTOR_STARTED, EXECUTOR_COMPLETED -> "Executor is generating structured output";
      case CRITIC_STARTED -> "Critic is verifying claims and evidence";
      case CRITIC_RETRY_REQUIRED, EVIDENCE_REFRESHED -> "Adding evidence based on Critic feedback";
      case RETRYING -> "Task execution failed. Retrying automatically";
      default -> "Analyzing video";
    };
  }

  private TaskStatus failed(Long id, String goal, AnalysisMode mode, String message) {
    var previous = checkpointService.previous(id, goal, mode);
    return previous == null
        ? TaskStatus.of(TaskStatus.State.FAILED, message)
        : new TaskStatus(
            TaskStatus.State.FAILED,
            TaskStatus.completed(previous).result(),
            message + ". Previous report retained");
  }

  public com.example.server.dto.TaskEvent snapshot(Long id, String goal, AnalysisMode mode) {
    TaskStage before = stage(id, goal, mode);
    TaskStatus status = current(id, goal, mode);
    TaskStage after = stage(id, goal, mode);
    if (after != before) status = current(id, goal, mode);
    if (status.state() == TaskStatus.State.COMPLETED) after = TaskStage.COMPLETED;
    else if (status.state() == TaskStatus.State.QUEUED) after = TaskStage.QUEUED;
    else if (status.state() == TaskStatus.State.PROCESSING && after == TaskStage.COMPLETED)
      after = null;
    return com.example.server.dto.TaskEvent.of(status, after);
  }
}
