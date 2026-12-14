package com.example.server.service;

import com.example.server.dto.AgentFeedback;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/** Bounded user feedback history, independent of analysis checkpoints. */
@Service
public class AgentFeedbackService {
  private static final Logger log = LoggerFactory.getLogger(AgentFeedbackService.class);
  private static final int MAX_FEEDBACK_SAMPLES = 200;
  private static final Duration FEEDBACK_TTL = Duration.ofDays(30);
  private final StringRedisTemplate redisTemplate;
  private final ObjectMapper objectMapper;

  public AgentFeedbackService(StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
    this.redisTemplate = redisTemplate;
    this.objectMapper = objectMapper;
  }

  public void saveFeedback(AgentFeedback feedback) {
    try {
      redisTemplate
          .opsForList()
          .rightPush(
              feedbackKey(feedback.mediaId()),
              objectMapper.writeValueAsString(feedback.normalized()));
      redisTemplate.opsForList().trim(feedbackKey(feedback.mediaId()), -MAX_FEEDBACK_SAMPLES, -1);
      redisTemplate.expire(feedbackKey(feedback.mediaId()), FEEDBACK_TTL);
    } catch (Exception e) {
      throw new IllegalStateException("Failed to save Agent user feedback", e);
    }
  }

  public List<AgentFeedback> loadFeedback(Long mediaId) {
    List<String> values = redisTemplate.opsForList().range(feedbackKey(mediaId), 0, -1);
    if (values == null) return List.of();
    return values.stream()
        .map(
            value -> {
              try {
                return objectMapper.readValue(value, AgentFeedback.class);
              } catch (Exception e) {
                log.warn("agent_feedback_deserialize_failed mediaId={}", mediaId, e);
                return null;
              }
            })
        .filter(java.util.Objects::nonNull)
        .toList();
  }

  static String feedbackKey(Long mediaId) {
    return "agent:feedback:" + mediaId;
  }
}
