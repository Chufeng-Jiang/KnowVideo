package com.example.server.service;

import com.example.server.dto.TaskStage;
import com.example.server.dto.VideoChunk;
import com.example.server.dto.VideoContext;
import com.example.server.repository.AgentCheckpointRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Media context and chunk snapshots, including atomic vector repair scheduling. */
@Service
public class MediaCheckpointService {
  private final AgentCheckpointRepository checkpointRepository;

  public MediaCheckpointService(AgentCheckpointRepository checkpointRepository) {
    this.checkpointRepository = checkpointRepository;
  }

  public VideoContext loadContext(Long mediaId) {
    return checkpointRepository.read(
        mediaId, mediaCheckpoint("context"), checkpointKey(mediaId), "context", VideoContext.class);
  }

  private String chunkField = "chunks:v2";

  @org.springframework.beans.factory.annotation.Autowired
  void configureChunkSchema(
      @org.springframework.beans.factory.annotation.Value("${ai.embedding.model}") String model,
      @org.springframework.beans.factory.annotation.Value("${ai.embedding.revision:1}")
          String revision) {
    chunkField = com.example.server.utils.EmbeddingUtils.schemaKey(model, revision);
  }

  public List<VideoChunk> loadChunks(Long mediaId) {
    return checkpointRepository.read(
        mediaId,
        mediaCheckpoint(chunkField),
        checkpointKey(mediaId),
        chunkField,
        new TypeReference<List<VideoChunk>>() {});
  }

  public VideoChunk loadChunkProgress(Long mediaId, long startMs) {
    String field = chunkField + ":part:" + startMs;
    return checkpointRepository.read(
        mediaId,
        mediaCheckpoint(field),
        checkpointKey(mediaId) + ":chunk-progress:" + chunkField,
        field,
        VideoChunk.class);
  }

  public void saveChunkProgress(Long mediaId, VideoChunk chunk) {
    String field = chunkField + ":part:" + chunk.startMs();
    checkpointRepository.writeStandalone(
        mediaId,
        mediaCheckpoint(field),
        checkpointKey(mediaId) + ":chunk-progress:" + chunkField,
        field,
        TaskStage.CONTEXT_COMPLETED,
        chunk);
  }

  public void clearChunkProgress(Long mediaId) {
    checkpointRepository.deleteByPrefix(
        mediaId,
        mediaCheckpoint(chunkField + ":part:"),
        checkpointKey(mediaId) + ":chunk-progress:" + chunkField);
  }

  public void saveContext(Long mediaId, VideoContext context) {
    VideoContext reusableContext = new VideoContext(context.source(), "", context.segments());
    checkpointRepository.write(
        mediaId,
        mediaCheckpoint("context"),
        mediaCheckpoint("stage"),
        checkpointKey(mediaId),
        "context",
        TaskStage.CONTEXT_COMPLETED,
        reusableContext);
  }

  String pendingVectorKey() {
    return "vector:pending:" + chunkField;
  }

  @Transactional
  public void saveChunks(Long mediaId, List<VideoChunk> chunks) {
    checkpointRepository.write(
        mediaId,
        mediaCheckpoint(chunkField),
        mediaCheckpoint("stage"),
        checkpointKey(mediaId),
        chunkField,
        TaskStage.CHUNKS_COMPLETED,
        List.copyOf(chunks));
    if (!chunks.isEmpty()) {
      checkpointRepository.writeStandalone(
          mediaId,
          pendingVectorKey(),
          checkpointKey(mediaId),
          "vectorPending",
          TaskStage.CHUNKS_COMPLETED,
          Boolean.TRUE);
    }
    clearChunkProgress(mediaId);
  }

  private String checkpointKey(Long mediaId) {
    return "agent:checkpoint:" + mediaId;
  }

  private String mediaCheckpoint(String field) {
    return "media:" + field;
  }
}
