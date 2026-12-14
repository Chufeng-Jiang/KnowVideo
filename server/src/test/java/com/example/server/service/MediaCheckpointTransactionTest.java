package com.example.server.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.example.server.dto.VideoChunk;
import com.example.server.repository.AgentCheckpointRepository;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class MediaCheckpointTransactionTest {
  @Test
  void finalSnapshotPendingMarkerAndProgressCleanupShareOneTransaction() {
    var repository = mock(AgentCheckpointRepository.class);
    var manager = new RecordingTransactions();
    var service = proxied(repository, manager);
    doAnswer(
            call -> {
              assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
              return null;
            })
        .when(repository)
        .write(anyLong(), anyString(), anyString(), anyString(), anyString(), any(), any());
    doAnswer(
            call -> {
              assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
              return null;
            })
        .when(repository)
        .writeStandalone(anyLong(), anyString(), anyString(), anyString(), any(), any());
    doAnswer(
            call -> {
              assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
              return null;
            })
        .when(repository)
        .deleteByPrefix(anyLong(), anyString(), anyString());
    service.saveChunks(7L, chunks());
    var order = inOrder(repository);
    order
        .verify(repository)
        .write(anyLong(), anyString(), anyString(), anyString(), anyString(), any(), any());
    order
        .verify(repository)
        .writeStandalone(anyLong(), anyString(), anyString(), anyString(), any(), any());
    order.verify(repository).deleteByPrefix(anyLong(), anyString(), anyString());
    assertEquals(1, manager.commits);
    assertEquals(0, manager.rollbacks);
  }

  @Test
  void pendingMarkerFailureRollsBackAndDoesNotDeleteResumableProgress() {
    var repository = mock(AgentCheckpointRepository.class);
    var manager = new RecordingTransactions();
    var service = proxied(repository, manager);
    doThrow(new IllegalStateException("DB unavailable"))
        .when(repository)
        .writeStandalone(anyLong(), anyString(), anyString(), anyString(), any(), any());
    assertThrows(IllegalStateException.class, () -> service.saveChunks(7L, chunks()));
    verify(repository, never()).deleteByPrefix(anyLong(), anyString(), anyString());
    assertEquals(0, manager.commits);
    assertEquals(1, manager.rollbacks);
  }

  private List<VideoChunk> chunks() {
    return List.of(new VideoChunk(0, 1, "summary", List.of(), List.of(), List.of()));
  }

  private MediaCheckpointService proxied(
      AgentCheckpointRepository repository, RecordingTransactions manager) {
    var factory = new ProxyFactory(new MediaCheckpointService(repository));
    factory.addAdvice(
        new TransactionInterceptor(manager, new AnnotationTransactionAttributeSource()));
    return (MediaCheckpointService) factory.getProxy();
  }

  static class RecordingTransactions extends AbstractPlatformTransactionManager {
    int commits;
    int rollbacks;

    protected Object doGetTransaction() {
      return new Object();
    }

    protected void doBegin(Object transaction, TransactionDefinition definition) {}

    protected void doCommit(DefaultTransactionStatus status) {
      commits++;
    }

    protected void doRollback(DefaultTransactionStatus status) {
      rollbacks++;
    }
  }
}
