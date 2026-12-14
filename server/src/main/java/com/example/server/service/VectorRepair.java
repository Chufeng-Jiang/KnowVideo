package com.example.server.service;

import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
public class VectorRepair {
  private final JdbcTemplate db;
  private final AgentCheckpointService checkpoints;
  private final QdrantVectorStore vectors;
  private final VideoChunkingService chunking;
  private final RedissonClient locks;
  private final boolean enabled;

  public VectorRepair(
      JdbcTemplate db,
      AgentCheckpointService checkpoints,
      QdrantVectorStore vectors,
      VideoChunkingService chunking,
      RedissonClient locks,
      @Value("${vector.qdrant.enabled:true}") boolean enabled) {
    this.db = db;
    this.checkpoints = checkpoints;
    this.vectors = vectors;
    this.chunking = chunking;
    this.locks = locks;
    this.enabled = enabled;
  }

  public void complete(Long id) {
    if (enabled)
      db.update(
          "DELETE FROM agent_checkpoints WHERE media_id=? AND checkpoint_key=?",
          id,
          checkpoints.pendingVectorKey());
  }

  private boolean exists(Long id) {
    return !db.queryForList("SELECT id FROM media_files WHERE id=?", Long.class, id).isEmpty();
  }

  @Scheduled(fixedDelay = 60000)
  public void retry() {
    if (!enabled) return;
    String key = checkpoints.pendingVectorKey();
    for (Long id :
        db.queryForList(
            "SELECT media_id FROM agent_checkpoints WHERE checkpoint_key=? AND updated_at<NOW(3)-INTERVAL 2 MINUTE ORDER BY updated_at LIMIT 8",
            Long.class,
            key)) {
      var lock = locks.getLock("lock:analysis-chunks:" + id);
      if (!lock.tryLock()) continue;
      try (var budget = AgentExecutionBudget.open(90_000)) {
        if (db.update(
                "UPDATE agent_checkpoints SET updated_at=NOW(3) WHERE media_id=? AND checkpoint_key=? AND updated_at<NOW(3)-INTERVAL 2 MINUTE",
                id,
                key)
            != 1) continue;
        if (!exists(id)) {
          removeDeletedMedia(id);
          continue;
        }
        var chunks = checkpoints.loadChunks(id);
        if (chunks == null || chunks.isEmpty()) continue;
        chunks =
            chunking.repairEmbeddings(
                chunks,
                progress -> {
                  if (!exists(id))
                    throw new IllegalStateException("Media was deleted during vector repair");
                  checkpoints.saveChunks(id, progress);
                });
        if (!exists(id)) {
          removeDeletedMedia(id);
          continue;
        }
        int written = vectors.upsert(id, chunks);
        if (!exists(id)) {
          removeDeletedMedia(id);
        } else if (chunks.stream().noneMatch(VideoChunkingService::needsEmbedding)
            && written == VideoChunkingService.expectedVectors(chunks)) {
          complete(id);
        }
      } catch (RuntimeException e) {
        org.slf4j.LoggerFactory.getLogger(getClass())
            .warn("vector_repair_failed mediaId={}", id, e);
      } finally {
        if (lock.isHeldByCurrentThread()) lock.unlock();
      }
    }
  }

  private void removeDeletedMedia(Long id) {
    vectors.deleteMedia(id);
    checkpoints.deleteMedia(id);
    complete(id);
  }
}
