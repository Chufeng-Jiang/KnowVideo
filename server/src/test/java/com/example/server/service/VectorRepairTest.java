package com.example.server.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.example.server.dto.VideoChunk;
import com.example.server.utils.AiModelClient;
import com.example.server.utils.EmbeddingUtils;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.jdbc.core.JdbcTemplate;

class VectorRepairTest {
  final JdbcTemplate db = mock(JdbcTemplate.class);
  final AgentCheckpointService checkpoints = mock(AgentCheckpointService.class);
  final QdrantVectorStore vectors = mock(QdrantVectorStore.class);
  final EmbeddingUtils embedding = mock(EmbeddingUtils.class);
  final RedissonClient redis = mock(RedissonClient.class);
  final RLock lock = mock(RLock.class);
  final AtomicReference<List<VideoChunk>> saved = new AtomicReference<>();
  VectorRepair repair;

  @BeforeEach
  void setup() {
    when(checkpoints.pendingVectorKey()).thenReturn("pending");
    when(db.queryForList(startsWith("SELECT media_id"), eq(Long.class), eq("pending")))
        .thenReturn(List.of(7L));
    when(db.queryForList("SELECT id FROM media_files WHERE id=?", Long.class, 7L))
        .thenReturn(List.of(7L));
    when(db.update(startsWith("UPDATE agent_checkpoints"), eq(7L), eq("pending"))).thenReturn(1);
    when(redis.getLock("lock:analysis-chunks:7")).thenReturn(lock);
    when(lock.tryLock()).thenReturn(true);
    when(lock.isHeldByCurrentThread()).thenReturn(true);
    when(checkpoints.loadChunks(7L)).thenAnswer(c -> saved.get());
    doAnswer(
            c -> {
              saved.set(c.getArgument(1));
              return null;
            })
        .when(checkpoints)
        .saveChunks(eq(7L), anyList());
    var builder =
        new VideoChunkingService(mock(AiModelClient.class), embedding, mock(AgentTelemetry.class));
    repair = new VectorRepair(db, checkpoints, vectors, builder, redis, true);
  }

  VideoChunk chunk(long start, String text, List<Double> vector) {
    return new VideoChunk(start, start + 1, text, List.of(), List.of(), vector);
  }

  @Test
  void allMissingVectorsAreGeneratedPersistedAndIndexed() {
    saved.set(List.of(chunk(0, "text", List.of())));
    when(embedding.embed("text")).thenReturn(List.of(1d));
    when(vectors.upsert(eq(7L), anyList())).thenReturn(1);
    repair.retry();
    assertEquals(List.of(1d), saved.get().getFirst().embedding());
    var order = inOrder(checkpoints, vectors, db);
    order.verify(checkpoints).saveChunks(eq(7L), anyList());
    order.verify(vectors).upsert(eq(7L), anyList());
    order.verify(db).update(startsWith("DELETE FROM agent_checkpoints"), eq(7L), eq("pending"));
    verify(lock).unlock();
  }

  @Test
  void partialGenerationCannotClearTheMarkerAndRetrySkipsCompletedVectors() {
    saved.set(List.of(chunk(0, "first", List.of()), chunk(1, "second", List.of())));
    when(embedding.embed("first")).thenReturn(List.of(1d));
    when(embedding.embed("second"))
        .thenThrow(new IllegalStateException("offline"))
        .thenReturn(List.of(2d));
    when(vectors.upsert(eq(7L), anyList())).thenReturn(1, 2);
    repair.retry();
    verify(db, never()).update(startsWith("DELETE FROM agent_checkpoints"), eq(7L), eq("pending"));
    repair.retry();
    verify(embedding, times(1)).embed("first");
    verify(embedding, times(2)).embed("second");
    verify(db, times(1)).update(startsWith("DELETE FROM agent_checkpoints"), eq(7L), eq("pending"));
  }

  @Test
  void uploadFailureKeepsGeneratedVectorsForTheNextAttempt() {
    saved.set(List.of(chunk(0, "text", List.of())));
    when(embedding.embed("text")).thenReturn(List.of(1d));
    when(vectors.upsert(eq(7L), anyList()))
        .thenThrow(new IllegalStateException("offline"))
        .thenReturn(1);
    repair.retry();
    verify(db, never()).update(startsWith("DELETE FROM agent_checkpoints"), eq(7L), eq("pending"));
    repair.retry();
    verify(embedding, times(1)).embed("text");
    verify(lock, times(2)).unlock();
  }

  @Test
  void busyBuildLockPreventsDuplicateRepair() {
    when(lock.tryLock()).thenReturn(false);
    repair.retry();
    verify(checkpoints, never()).loadChunks(anyLong());
    verifyNoInteractions(embedding, vectors);
    verify(lock, never()).unlock();
  }

  @Test
  void deletedMediaIsCleanedWithoutRegeneratingOrUploading() {
    when(db.queryForList("SELECT id FROM media_files WHERE id=?", Long.class, 7L))
        .thenReturn(List.of());
    repair.retry();
    verify(vectors).deleteMedia(7L);
    verify(checkpoints).deleteMedia(7L);
    verify(vectors, never()).upsert(anyLong(), anyList());
    verifyNoInteractions(embedding);
  }

  @Test
  void deletionDuringUploadRemovesAllVersionedPoints() {
    saved.set(List.of(chunk(0, "text", List.of(1d))));
    when(db.queryForList("SELECT id FROM media_files WHERE id=?", Long.class, 7L))
        .thenReturn(List.of(7L), List.of(7L), List.of());
    when(vectors.upsert(eq(7L), anyList())).thenReturn(1);
    repair.retry();
    verify(vectors).deleteMedia(7L);
    verify(checkpoints).deleteMedia(7L);
  }
}
