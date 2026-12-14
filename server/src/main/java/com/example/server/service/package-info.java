/**
 * Core business layer: video analysis orchestration, processing, retrieval, and state management.
 *
 * <p>Responsibilities fall into four groups:
 *
 * <ul>
 *   <li><b>Orchestration</b> -- {@code AiService} (application entry), {@code AgentLoopService}
 *       (bounded Planner/Executor/Critic loop), {@code AnalysisDispatchService} (submission, rate
 *       limits, idempotency), {@code AnalysisStatusService} (status aggregation).
 *   <li><b>Video processing</b> -- {@code VideoContextService}, {@code
 *       SegmentedTranscriptionService}, {@code VideoChunkingService}、{@code AudioExportService}。
 *   <li><b>Retrieval and long content</b> -- {@code LongVideoContextService}, {@code
 *       VideoEvidenceRetrievalService}, {@code QdrantVectorStore}、{@code
 *       EvidenceVerificationService}。
 *   <li><b>State and support</b> -- {@code AgentCheckpointService} (MySQL source of truth, Redis
 *       hot cache), {@code AgentTelemetry}, {@code TaskEventService}, {@code
 *       FailedAnalysisTaskService}, and related services.
 * </ul>
 *
 * <p>The {@code service.mode} package provides multiple modes. Orchestration reads {@code
 * ModeProfile} to select role behavior and add modes without changing the core flow.
 */
package com.example.server.service;
