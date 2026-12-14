package com.example.server.service;

import com.example.server.dto.AgentState;
import com.example.server.dto.AnalysisMode;
import com.example.server.dto.TaskStatus;
import com.example.server.dto.VideoContext;
import com.example.server.dto.VideoEvidenceHit;
import com.example.server.service.mode.ModeRegistry;
import com.example.server.utils.AiModelClient;
import com.example.server.utils.AnalysisTaskKeys;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

@Service
public class FollowUpService {
  private static final Logger log = LoggerFactory.getLogger(FollowUpService.class);

  /** Redis prefix for follow-up history. */
  private static final String FOLLOW_UP_HISTORY_KEY_PREFIX = "followup:history:";

  /** Maximum follow-up turns retained per video. */
  private static final int FOLLOW_UP_HISTORY_MAX = 10;

  /** Follow-up history retention period. */
  private static final Duration FOLLOW_UP_HISTORY_TTL = Duration.ofDays(7);

  private final AgentCheckpointService checkpointService;
  private final AgentLoopService agentLoopService;
  private final AgentTelemetry telemetry;
  private final LongVideoContextService longVideoContextService;
  private final ModeRegistry modeRegistry;
  private final StringRedisTemplate redisTemplate;
  private final AiModelClient modelClient;
  private final ObjectMapper objectMapper;

  public FollowUpService(
      AgentCheckpointService checkpointService,
      AgentLoopService agentLoopService,
      AgentTelemetry telemetry,
      LongVideoContextService longVideoContextService,
      ModeRegistry modeRegistry,
      StringRedisTemplate redisTemplate,
      AiModelClient modelClient,
      ObjectMapper objectMapper) {
    this.checkpointService = checkpointService;
    this.agentLoopService = agentLoopService;
    this.telemetry = telemetry;
    this.longVideoContextService = longVideoContextService;
    this.modeRegistry = modeRegistry;
    this.redisTemplate = redisTemplate;
    this.modelClient = modelClient;
    this.objectMapper = objectMapper;
  }

  public String followUp(Long mediaId, String originalGoal, String question) {
    return followUp(mediaId, originalGoal, question, AnalysisMode.GENERAL);
  }

  public String followUp(Long mediaId, String originalGoal, String question, AnalysisMode mode) {
    AnalysisMode resolvedMode = mode == null ? AnalysisMode.GENERAL : mode;
    VideoContext context = checkpointService.loadContext(mediaId);
    if (context == null) throw new VideoContextNotReadyException();

    String traceId = telemetry.start(mediaId, question, resolvedMode);
    telemetry.bind(traceId);
    try {
      return agentLoopService.executeWithinBudget(
          () -> {
            AgentState previous =
                originalGoal == null
                    ? null
                    : checkpointService.loadResult(mediaId, originalGoal, resolvedMode);
            String historyKey = followUpHistoryKey(mediaId, originalGoal, resolvedMode);
            List<String> history = loadFollowUpHistory(historyKey, mediaId);
            String evidenceSummary =
                retrieveEvidenceWithFunctionCalling(mediaId, context, question);
            String followUpGoal =
                contextualQuestion(originalGoal, previous, question, history, evidenceSummary);
            VideoContext followUpContext =
                new VideoContext(context.source(), followUpGoal, context.segments());
            String answer =
                TaskStatus.completed(
                        agentLoopService.run(null, followUpContext, modeRegistry.of(resolvedMode)))
                    .result();
            saveFollowUpHistory(historyKey, mediaId, question, answer);
            return answer;
          });
    } finally {
      telemetry.flush(traceId);
      telemetry.clear();
    }
  }

  private String contextualQuestion(
      String originalGoal,
      AgentState previous,
      String question,
      List<String> history,
      String evidenceSummary) {
    StringBuilder sb =
        new StringBuilder(
            "This is a follow-up question about the same video. Answer using the original video evidence and previous analysis.\n");
    if (originalGoal != null && !originalGoal.isBlank()) {
      sb.append("Original goal: ").append(originalGoal).append("\n");
    }
    if (previous != null && previous.result() != null) {
      String previousResult = previous.result().toMarkdown();
      if (previousResult.length() > 4_000) previousResult = previousResult.substring(0, 4_000);
      sb.append("Previous analysis: ").append(previousResult).append("\n");
    }
    if (history != null && !history.isEmpty()) {
      sb.append("Conversation history:\n");
      for (String item : history) {
        sb.append(limit(item, 800)).append("\n");
      }
    }
    if (evidenceSummary != null && !evidenceSummary.isBlank()) {
      sb.append("Evidence retrieved through Function Calling:\n")
          .append(limit(evidenceSummary, 5000))
          .append("\n");
    }
    String current = "\nCurrent follow-up question: " + question;
    return limit(sb.toString(), Math.max(0, 12000 - current.length())) + current;
  }

  private List<String> loadFollowUpHistory(String key, Long mediaId) {
    try {
      List<String> history = redisTemplate.opsForList().range(key, 0, FOLLOW_UP_HISTORY_MAX - 1);
      return history == null ? List.of() : history;
    } catch (Exception e) {
      log.warn("Failed to read follow-up history mediaId={}", mediaId, e);
      return List.of();
    }
  }

  private void saveFollowUpHistory(String key, Long mediaId, String question, String answer) {
    try {
      String entry = "Question: " + question + "\nAnswer: " + answer;
      String index = "followup:index:" + mediaId;
      redisTemplate.opsForSet().add(index, key);
      redisTemplate.expire(index, FOLLOW_UP_HISTORY_TTL.plusDays(1));
      redisTemplate.opsForList().rightPush(key, entry);
      redisTemplate.opsForList().trim(key, -FOLLOW_UP_HISTORY_MAX, -1);
      redisTemplate.expire(key, FOLLOW_UP_HISTORY_TTL);
    } catch (Exception e) {
      log.warn("Failed to save follow-up history mediaId={}", mediaId, e);
    }
  }

  private String followUpHistoryKey(Long mediaId, String originalGoal, AnalysisMode mode) {
    String scopedGoal =
        originalGoal == null || originalGoal.isBlank()
            ? "__FOLLOW_UP_WITHOUT_ORIGINAL_GOAL__"
            : originalGoal;
    return FOLLOW_UP_HISTORY_KEY_PREFIX
        + mediaId
        + ":"
        + AnalysisTaskKeys.goalDigest(scopedGoal, mode);
  }

  /**
   * Lightweight Function Calling: retrieve video evidence with searchEvidence and return a summary.
   * Failures never block the main follow-up flow.
   */
  private String retrieveEvidenceWithFunctionCalling(
      Long mediaId, VideoContext context, String question) {
    try {
      ToolSpecification searchTool =
          ToolSpecification.builder()
              .name("searchEvidence")
              .description(
                  "Search the video timeline for relevant evidence and return timestamps, transcripts, and OCR text.")
              .parameters(
                  JsonObjectSchema.builder()
                      .addStringProperty("query", "Search keywords or a question")
                      .required("query")
                      .build())
              .build();

      String systemPrompt =
          """
                    You are a video evidence retrieval assistant. Use searchEvidence to retrieve evidence relevant to the follow-up question.
                    Call the tool again if needed. Finish with a brief English summary of the retrieved evidence.
                    """;
      String userPrompt = "Current follow-up question: " + question;

      return modelClient.chatWithTools(
          "FOLLOW_UP_RETRIEVAL",
          systemPrompt,
          userPrompt,
          List.of(searchTool),
          arguments -> {
            String query = extractQuery(arguments);
            VideoContext searchContext =
                new VideoContext(context.source(), query, context.segments());
            List<VideoEvidenceHit> hits =
                longVideoContextService.searchEvidence(mediaId, searchContext);
            return formatHits(hits);
          },
          3);
    } catch (AgentExecutionBudget.DeadlineExceededException e) {
      throw e;
    } catch (Exception e) {
      log.warn(
          "Function Calling retrieval failed; skipping enhanced retrieval mediaId={}", mediaId, e);
      return "";
    }
  }

  private String extractQuery(String arguments) {
    try {
      JsonNode node = objectMapper.readTree(arguments);
      JsonNode query = node.get("query");
      if (query == null
          || !query.isTextual()
          || query.asText().isBlank()
          || query.asText().length() > 500)
        throw new IllegalArgumentException("Invalid search query");
      return query.asText().trim();
    } catch (Exception e) {
      throw new IllegalArgumentException(
          "searchEvidence requires a query of 1 to 500 characters", e);
    }
  }

  private String limit(String value, int max) {
    return value.length() <= max ? value : value.substring(0, max);
  }

  private String formatHits(List<VideoEvidenceHit> hits) {
    if (hits == null || hits.isEmpty()) {
      return "No relevant evidence found";
    }
    StringBuilder sb = new StringBuilder();
    int limit = Math.min(hits.size(), 5);
    for (int i = 0; i < limit; i++) {
      VideoEvidenceHit hit = hits.get(i);
      sb.append(i + 1)
          .append(". [")
          .append(hit.startMs())
          .append("ms-")
          .append(hit.endMs())
          .append("ms] ")
          .append(hit.snippet() == null ? "" : hit.snippet())
          .append("\n");
      if (hit.transcript() != null && !hit.transcript().isBlank()) {
        sb.append("Transcript: ").append(limit(hit.transcript(), 600)).append("\n");
      }
      if (hit.ocrTexts() != null && !hit.ocrTexts().isEmpty()) {
        sb.append("OCR：").append(limit(String.join(" ", hit.ocrTexts()), 300)).append("\n");
      }
    }
    return sb.toString();
  }
}
