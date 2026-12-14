package com.example.server.service.mode;

import com.example.server.dto.AnalysisMode;
import java.util.List;

/**
 * All mode-specific configuration in one data structure.
 *
 * <p>Append these instructions to the base Planner / Executor / Critic prompts to change role
 * behavior without changing {@code AgentLoopService} orchestration.
 *
 * <p>GENERAL uses three empty instructions, preserving the original prompts and default behavior.
 *
 * @param mode The analysis mode
 * @param displayName User-facing mode name
 * @param planInstruction Planner instructions for task decomposition
 * @param executeInstruction Executor instructions for additional output sections
 * @param criticInstruction Critic instructions for verification priorities
 * @param requiredSectionKeys Required structured section keys
 */
public record ModeProfile(
    AnalysisMode mode,
    String displayName,
    String planInstruction,
    String executeInstruction,
    String criticInstruction,
    List<String> requiredSectionKeys) {
  public ModeProfile {
    planInstruction = planInstruction == null ? "" : planInstruction;
    executeInstruction = executeInstruction == null ? "" : executeInstruction;
    criticInstruction = criticInstruction == null ? "" : criticInstruction;
    requiredSectionKeys =
        requiredSectionKeys == null ? List.of() : requiredSectionKeys.stream().distinct().toList();
  }
}
