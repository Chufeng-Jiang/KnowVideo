package com.example.server.service.mode;

import com.example.server.dto.AnalysisMode;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Mode registry containing the {@link ModeProfile} for each {@link AnalysisMode}.
 *
 * <p>This is the extension point for multiple modes: add an {@link AnalysisMode} enum value and
 * {@code register(...)} a Profile in this constructor. Reuse the existing Planner/Executor/Critic
 * orchestration, temporal context, evidence binding, and checkpoints unchanged.
 *
 * <p>GENERAL registers an empty-instruction Profile to preserve behavior when no mode is specified.
 */
@Component
public class ModeRegistry {

  private final Map<AnalysisMode, ModeProfile> profiles = new EnumMap<>(AnalysisMode.class);

  public ModeRegistry() {
    // Default mode: empty instructions preserve existing behavior and provide a fallback.
    register(new ModeProfile(AnalysisMode.GENERAL, "General analysis", "", "", "", List.of()));

    // Learning mode: emphasize structured knowledge.
    register(
        new ModeProfile(
            AnalysisMode.LEARNING,
            "Study and review",
            "Decompose tasks by topic rather than chronology, covering key concepts, principles, and common points of confusion.",
            "In addition to conclusions, produce these sections: "
                + "key=outline concept outline, key=keypoints key and difficult topics, "
                + "key=quiz self-test questions with answers, key=pitfalls common mistakes.",
            "Also check whether concepts form a coherent system, explanations skip steps, and self-tests cover core concepts.",
            List.of("outline", "keypoints", "quiz", "pitfalls")));

    // Review mode: emphasize critical scrutiny.
    register(
        new ModeProfile(
            AnalysisMode.REVIEW,
            "Content review",
            "Break the goal into verifiable review items for each major argument.",
            "In addition to conclusions, produce these sections: "
                + "key=fallacies logical gaps, key=exaggerations overstatements, "
                + "key=omissions omissions, key=doubtful questionable claims with reasons.",
            "Apply stricter scrutiny: is the evidence sufficient, are concepts conflated, and do citations support the claims? "
                + "Insufficient evidence must fail verification.",
            List.of("fallacies", "exaggerations", "omissions", "doubtful")));

    // Creation mode: emphasize timestamped highlights.
    register(
        new ModeProfile(
            AnalysisMode.CREATION,
            "Content creation",
            "Decompose the goal into publishable assets: highlights, usable clips, and audience hooks.",
            "In addition to conclusions, produce these sections: "
                + "key=highlights highlight clips with start/end timestamps, key=titles alternative titles, "
                + "key=intro description copy, key=script narration script points.",
            "Verify that every highlight has real timestamps and the copy reflects the actual video. Do not fabricate content.",
            List.of("highlights", "titles", "intro", "script")));

    // Startup check: every AnalysisMode must register a Profile. Otherwise writers (AgentLoop using
    // of(mode).mode()) fall back to GENERAL keys while readers (status/asyncAnalyze) use
    // mode-specific keys,
    // hiding results and causing repeated computation. Fail at startup rather than deploy
    // inconsistent keys.
    for (AnalysisMode value : AnalysisMode.values()) {
      if (!profiles.containsKey(value)) {
        throw new IllegalStateException("AnalysisMode has no registered ModeProfile: " + value);
      }
    }
  }

  private void register(ModeProfile profile) {
    profiles.put(profile.mode(), profile);
  }

  /**
   * Get the mode Profile; fall back to GENERAL if unregistered so a configuration is always
   * available.
   */
  public ModeProfile of(AnalysisMode mode) {
    return profiles.getOrDefault(mode, profiles.get(AnalysisMode.GENERAL));
  }
}
