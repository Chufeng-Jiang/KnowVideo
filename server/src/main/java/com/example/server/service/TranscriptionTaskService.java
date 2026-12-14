package com.example.server.service;

import com.example.server.dto.TaskStage;
import com.example.server.dto.TaskStatus;
import com.example.server.entity.MediaFile;
import com.example.server.mapper.MediaFileMapper;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

@Service
public class TranscriptionTaskService {

  private static final Logger log = LoggerFactory.getLogger(TranscriptionTaskService.class);
  private static final Duration ACTIVE_TTL = Duration.ofHours(2);

  private final MediaFileMapper mediaFileMapper;
  private final VideoTranscriptionService videoTranscriptionService;
  private final MediaService mediaService;
  private final StringRedisTemplate redisTemplate;
  private final TaskEventService taskEventService;

  private final org.springframework.jdbc.core.JdbcTemplate db;
  private final org.redisson.api.RedissonClient locks;
  private final org.springframework.core.task.TaskExecutor worker;

  public TranscriptionTaskService(
      org.springframework.jdbc.core.JdbcTemplate db,
      org.redisson.api.RedissonClient locks,
      @org.springframework.beans.factory.annotation.Qualifier("aiTaskExecutor")
          org.springframework.core.task.TaskExecutor worker,
      MediaFileMapper mediaFileMapper,
      VideoTranscriptionService videoTranscriptionService,
      MediaService mediaService,
      StringRedisTemplate redisTemplate,
      TaskEventService taskEventService) {
    this.db = db;
    this.locks = locks;
    this.worker = worker;
    this.mediaFileMapper = mediaFileMapper;
    this.videoTranscriptionService = videoTranscriptionService;
    this.mediaService = mediaService;
    this.redisTemplate = redisTemplate;
    this.taskEventService = taskEventService;
  }

  public boolean queue(Long mediaId) {
    try {
      db.update("INSERT INTO transcription_jobs(media_id) VALUES(?)", mediaId);
    } catch (org.springframework.dao.DuplicateKeyException duplicate) {
      return false;
    }
    setState(mediaId, TaskStatus.State.QUEUED, ACTIVE_TTL);
    taskEventService.publishTranscription(
        mediaId,
        TaskStatus.of(TaskStatus.State.QUEUED, "Text extraction queued"),
        TaskStage.QUEUED);
    return true;
  }

  private final java.util.Set<Long> submitted = java.util.concurrent.ConcurrentHashMap.newKeySet();

  @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 2000)
  public void recover() {
    for (Long id :
        db.queryForList(
            "SELECT media_id FROM transcription_jobs ORDER BY created_at LIMIT 20", Long.class)) {
      if (!submitted.add(id)) continue;
      try {
        worker.execute(
            () -> {
              try {
                var lock = locks.getLock("lock:transcription:" + id);
                if (!lock.tryLock()) return;
                try {
                  if (outstanding(id)) transcribe(id);
                } finally {
                  lock.unlock();
                }
              } finally {
                submitted.remove(id);
              }
            });
      } catch (org.springframework.core.task.TaskRejectedException busy) {
        submitted.remove(id);
        break;
      }
    }
  }

  private boolean outstanding(Long id) {
    return !db.queryForList("SELECT 1 FROM transcription_jobs WHERE media_id=?", Integer.class, id)
        .isEmpty();
  }

  public void transcribe(Long mediaId) {
    try {
      MediaFile mediaFile = mediaFileMapper.selectById(mediaId);
      if (mediaFile == null) return;
      try {
        redisTemplate.delete(stateKey(mediaId) + ":partial");
      } catch (RuntimeException e) {
        log.warn("partial_transcription_cleanup_failed mediaId={}", mediaId, e);
      }
      setState(mediaId, TaskStatus.State.PROCESSING, ACTIVE_TTL);
      taskEventService.publishTranscription(
          mediaId,
          TaskStatus.of(TaskStatus.State.PROCESSING, "Transcribing video audio"),
          TaskStage.ASR);
      String transcript =
          videoTranscriptionService.transcribe(
              mediaService.readableSource(mediaFile.getFilePath()));
      if (transcript == null || transcript.isBlank())
        throw new IllegalStateException("No text was extracted");
      MediaFile update = new MediaFile();
      update.setId(mediaId);
      update.setTranscriptText(transcript);
      // Analysis can finish while ASR is running. Update only the transcript so an older
      // MediaFile snapshot cannot overwrite the newly saved AI result or other fields.
      if (mediaFileMapper.updateById(update) == 0) return;
      mediaService.invalidateUserList(mediaFile.getUserId());
      setState(mediaId, TaskStatus.State.COMPLETED, Duration.ofDays(7));
      taskEventService.publishTranscription(
          mediaId, TaskStatus.completed(transcript), TaskStage.COMPLETED);
      log.info("transcription_completed mediaId={}", mediaId);
    } catch (SegmentedTranscriptionService.IncompleteTranscript partial) {
      String preview = partial.display();
      try {
        redisTemplate
            .opsForValue()
            .set(stateKey(mediaId) + ":partial", preview, Duration.ofHours(1));
      } catch (RuntimeException e) {
        log.warn("partial_transcription_cache_failed mediaId={}", mediaId, e);
      }
      setState(mediaId, TaskStatus.State.FAILED, Duration.ofHours(1));
      taskEventService.publishTranscription(
          mediaId,
          new TaskStatus(
              TaskStatus.State.FAILED,
              preview,
              "Partial transcription incomplete. You can extract again"),
          TaskStage.FAILED);
    } catch (Exception e) {
      setState(mediaId, TaskStatus.State.FAILED, Duration.ofHours(1));
      taskEventService.publishTranscription(
          mediaId,
          TaskStatus.of(TaskStatus.State.FAILED, "Text extraction failed. Please try again later"),
          TaskStage.FAILED);
      log.error("transcription_failed mediaId={}", mediaId, e);
    } finally {
      db.update("DELETE FROM transcription_jobs WHERE media_id=?", mediaId);
      clearActive(mediaId);
    }
  }

  public TaskStatus status(MediaFile mediaFile) {
    if (outstanding(mediaFile.getId())) {
      return TaskStatus.of(TaskStatus.State.PROCESSING, "Text extraction is queued or running");
    }
    boolean hasTranscript =
        mediaFile.getTranscriptText() != null && !mediaFile.getTranscriptText().isBlank();
    String stateValue;
    try {
      stateValue = redisTemplate.opsForValue().get(stateKey(mediaFile.getId()));
      if ("FAILED".equals(stateValue)) {
        String preview = redisTemplate.opsForValue().get(stateKey(mediaFile.getId()) + ":partial");
        if (preview != null)
          return new TaskStatus(
              TaskStatus.State.FAILED,
              preview,
              "Partial transcription incomplete. You can extract again");
      }
      if ((TaskStatus.State.QUEUED.name().equals(stateValue)
              || TaskStatus.State.PROCESSING.name().equals(stateValue))
          && Boolean.TRUE.equals(redisTemplate.hasKey(activeKey(mediaFile.getId())))) {
        TaskStatus.State state = TaskStatus.State.valueOf(stateValue);
        return TaskStatus.of(
            state, state == TaskStatus.State.QUEUED ? "Text extraction queued" : "Extracting text");
      }
    } catch (RuntimeException e) {
      // Runtime state is advisory when a durable transcript is already available.
      if (!hasTranscript) throw e;
      log.warn("transcription_state_read_failed_using_saved_text mediaId={}", mediaFile.getId(), e);
      return TaskStatus.completed(mediaFile.getTranscriptText());
    }
    if ("FAILED".equals(stateValue))
      return new TaskStatus(
          TaskStatus.State.FAILED,
          hasTranscript ? mediaFile.getTranscriptText() : null,
          hasTranscript
              ? "Transcription failed. Previous transcript retained"
              : "Text extraction failed. Please try again later");
    if (hasTranscript) {
      return TaskStatus.completed(mediaFile.getTranscriptText());
    }
    if (stateValue == null) {
      boolean active = Boolean.TRUE.equals(redisTemplate.hasKey(activeKey(mediaFile.getId())));
      return active
          ? TaskStatus.of(TaskStatus.State.PROCESSING, "Extracting text")
          : TaskStatus.of(TaskStatus.State.NOT_STARTED, "No text extraction task submitted yet");
    }
    try {
      return statusFor(TaskStatus.State.valueOf(stateValue), mediaFile);
    } catch (IllegalArgumentException e) {
      log.warn("invalid_transcription_state mediaId={} state={}", mediaFile.getId(), stateValue);
      return TaskStatus.of(TaskStatus.State.NOT_STARTED, "Task status unavailable");
    }
  }

  private TaskStatus statusFor(TaskStatus.State state, MediaFile mediaFile) {
    return switch (state) {
      case COMPLETED -> TaskStatus.completed(mediaFile.getTranscriptText());
      case FAILED -> TaskStatus.of(state, "Text extraction failed. Please try again later");
      case QUEUED, PROCESSING ->
          TaskStatus.of(
              TaskStatus.State.FAILED, "Text extraction was interrupted. Please submit again");
      case NOT_STARTED -> TaskStatus.of(state, "No text extraction task submitted yet");
    };
  }

  private void setState(Long mediaId, TaskStatus.State state, Duration ttl) {
    try {
      redisTemplate.opsForValue().set(stateKey(mediaId), state.name(), ttl);
    } catch (RuntimeException e) {
      log.warn("transcription_state_write_failed mediaId={} state={}", mediaId, state, e);
    }
  }

  private void clearActive(Long mediaId) {
    try {
      redisTemplate.delete(activeKey(mediaId));
    } catch (RuntimeException e) {
      log.warn("transcription_active_cleanup_failed mediaId={}", mediaId, e);
    }
  }

  private String activeKey(Long mediaId) {
    return "transcription:active:" + mediaId;
  }

  private String stateKey(Long mediaId) {
    return "transcription:state:" + mediaId;
  }
}
