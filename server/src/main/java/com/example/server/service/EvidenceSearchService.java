package com.example.server.service;

import com.example.server.dto.TaskStage;
import com.example.server.dto.VideoContext;
import com.example.server.dto.VideoEvidenceHit;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class EvidenceSearchService {
  private static final Logger log = LoggerFactory.getLogger(EvidenceSearchService.class);
  private final AgentCheckpointService checkpointService;
  private final AgentTelemetry telemetry;
  private final LongVideoContextService longVideoContextService;

  public EvidenceSearchService(
      AgentCheckpointService checkpointService,
      AgentTelemetry telemetry,
      LongVideoContextService longVideoContextService) {
    this.checkpointService = checkpointService;
    this.telemetry = telemetry;
    this.longVideoContextService = longVideoContextService;
  }

  public List<VideoEvidenceHit> searchEvidence(Long mediaId, String query) {
    VideoContext context = checkpointService.loadContext(mediaId);
    if (context == null) throw new VideoContextNotReadyException();

    String traceId = telemetry.start(mediaId, query);
    telemetry.bind(traceId);
    long started = System.nanoTime();
    try (var scope = AgentExecutionBudget.open(90000)) {
      VideoContext searchContext = new VideoContext(context.source(), query, context.segments());
      List<VideoEvidenceHit> hits = longVideoContextService.searchEvidence(mediaId, searchContext);
      telemetry.stage(traceId, TaskStage.RETRIEVAL.name(), started, true);
      return hits.stream()
          .map(
              hit ->
                  new VideoEvidenceHit(
                      hit.startMs(), hit.endMs(), hit.source(), hit.snippet(), "", List.of()))
          .toList();
    } catch (RuntimeException e) {
      telemetry.stage(traceId, TaskStage.RETRIEVAL.name(), started, false);
      throw e;
    } finally {
      telemetry.flush(traceId);
      telemetry.clear();
    }
  }
}
