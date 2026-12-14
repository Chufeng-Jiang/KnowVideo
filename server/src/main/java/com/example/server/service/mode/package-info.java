/**
 * Mode definitions and registration for the multi-mode Agent.
 *
 * <p>This subsystem extends goal-driven analysis: {@code ModeRegistry} holds the {@code
 * ModeProfile} for each {@link com.example.server.dto.AnalysisMode} (Planner / Executor / Critic
 * instructions and timestamp emphasis). Add an enum value and register a Profile to introduce a new
 * mode without changing core {@code AgentLoopService} orchestration.
 *
 * <p>Dependency direction: read by the {@code service} layer (AiService / AgentLoopService);
 * depends only on {@code dto}, never on orchestration.
 */
package com.example.server.service.mode;
