package com.example.server.service;

import com.example.server.dto.AgentFeedback;
import com.example.server.dto.AgentState;
import com.example.server.dto.AnalysisMode;
import com.example.server.dto.AnalysisResult;
import com.example.server.dto.EvaluationResult;
import com.example.server.dto.VideoContext;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class AgentEvaluationService {

  private final AgentCheckpointService checkpointService;
  private final EvidenceVerificationService evidenceVerificationService;

  public AgentEvaluationService(
      AgentCheckpointService checkpointService,
      EvidenceVerificationService evidenceVerificationService) {
    this.checkpointService = checkpointService;
    this.evidenceVerificationService = evidenceVerificationService;
  }

  public EvaluationResult evaluate(Long mediaId, String goal) {
    return evaluate(mediaId, goal, AnalysisMode.GENERAL);
  }

  public EvaluationResult evaluate(Long mediaId, String goal, AnalysisMode mode) {
    AnalysisMode resolvedMode = mode == null ? AnalysisMode.GENERAL : mode;
    VideoContext context = checkpointService.loadContext(mediaId);
    AgentState state = checkpointService.loadResult(mediaId, goal, resolvedMode);
    if (state == null) state = checkpointService.loadCriticState(mediaId, goal, resolvedMode);

    List<AgentFeedback> feedback =
        checkpointService.loadFeedback(mediaId).stream()
            .filter(item -> goal.equals(item.goal()) || goal.equals(item.correctedGoal()))
            .filter(item -> AnalysisMode.fromNullable(item.mode()) == resolvedMode)
            .toList();

    EvaluationResult metrics = evaluate(context, state);
    AgentFeedback last =
        feedback.stream().filter(f -> f.rating() != null).reduce((a, b) -> b).orElse(null);
    return metrics.withFeedback(
        AgentLoopService.isResultValid(
            state == null ? null : state.result(),
            new com.example.server.service.mode.ModeRegistry().of(resolvedMode)),
        last == null ? null : (last.rating() > 0 ? 1.0 : 0.0),
        last == null ? 0 : 1,
        feedback.size());
  }

  public EvaluationResult evaluate(VideoContext context, AgentState state) {
    AnalysisResult result = state == null ? null : state.result();
    boolean structuredValid = AgentLoopService.isResultValid(result, null);
    String criticStatus =
        state == null || state.critique() == null
            ? "PENDING"
            : state.critique().passed() ? "PASSED" : "NEEDS_REVIEW";
    var verification =
        evidenceVerificationService.verify(
            context, result, state == null ? null : state.critique());
    double citationMatchRate = verification.citationMatchRate();
    double timestampCoverageRate = verification.timestampCoverageRate();
    double evidenceSupportRate = citationMatchRate;
    var counts =
        new java.util.EnumMap<EvidenceVerificationService.Verdict, Integer>(
            EvidenceVerificationService.Verdict.class);
    int total = result == null ? 0 : result.conclusions().size();
    verification.verdicts().forEach(verdict -> counts.merge(verdict, 1, Integer::sum));
    int direct = counts.getOrDefault(EvidenceVerificationService.Verdict.DIRECT, 0);
    int reviewed = counts.getOrDefault(EvidenceVerificationService.Verdict.MODEL_REVIEWED, 0);
    int modelReviewedClaims = reviewed;
    int unknown = counts.getOrDefault(EvidenceVerificationService.Verdict.UNVERIFIED, 0);
    int conflicts = counts.getOrDefault(EvidenceVerificationService.Verdict.CONTRADICTED, 0);
    double claimBindingRate = total == 0 ? 0d : (double) (direct + unknown + reviewed) / total;
    double claimEvidenceSupportRate = total == 0 ? 0d : (double) direct / total;
    int contradictedClaims = conflicts;
    int unverifiedClaims = unknown;
    int missingClaims = total - direct - unknown - reviewed - conflicts;
    String semanticStatus =
        conflicts > 0
            ? "CONTRADICTED"
            : total == 0 || direct + unknown + reviewed < total
                ? "MISSING"
                : unknown > 0 ? "UNVERIFIED" : reviewed > 0 ? "MODEL_REVIEWED" : "DIRECT_QUOTE";
    boolean criticPassed = state != null && state.critique() != null && state.critique().passed();
    return new EvaluationResult(
        structuredValid,
        criticStatus,
        citationMatchRate,
        timestampCoverageRate,
        evidenceSupportRate,
        modelReviewedClaims,
        claimBindingRate,
        claimEvidenceSupportRate,
        contradictedClaims,
        unverifiedClaims,
        missingClaims,
        semanticStatus,
        criticPassed,
        null,
        null,
        null);
  }
}
