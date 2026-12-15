package com.example.server.utils;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.example.server.dto.VideoContext;
import com.example.server.service.AgentTelemetry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/** Exercises the real SDK and embedding HTTP client against a local OpenRouter-shaped gateway. */
class OpenRouterIntegrationTest {
  final ObjectMapper json = new ObjectMapper();
  final List<JsonNode> requests = new CopyOnWriteArrayList<>();
  final List<String> paths = new CopyOnWriteArrayList<>();
  final List<String> authorization = new CopyOnWriteArrayList<>();
  HttpServer server;
  ThreadPoolTaskExecutor executor;
  Function<JsonNode, Object> response;
  int status = 200;
  AgentTelemetry telemetry;

  @BeforeEach
  void start() throws Exception {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/api/v1/",
        exchange -> {
          paths.add(exchange.getRequestURI().getPath());
          authorization.add(exchange.getRequestHeaders().getFirst("Authorization"));
          JsonNode input = json.readTree(exchange.getRequestBody());
          requests.add(input);
          byte[] body = json.writeValueAsBytes(response.apply(input));
          exchange.getResponseHeaders().set("Content-Type", "application/json");
          exchange.sendResponseHeaders(status, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    server.start();
    executor = new ThreadPoolTaskExecutor();
    executor.setCorePoolSize(1);
    executor.setMaxPoolSize(1);
    executor.initialize();
  }

  @AfterEach
  void stop() {
    executor.shutdown();
    server.stop(0);
  }

  String baseUrl() {
    return "http://127.0.0.1:" + server.getAddress().getPort() + "/api/v1/";
  }

  AiModelClient client() {
    telemetry = mock(AgentTelemetry.class);
    when(telemetry.outputLimit(anyString(), anyLong(), anyDouble(), anyDouble(), anyDouble()))
        .thenReturn(2048);
    return new AiModelClient(
        "openrouter-fixture",
        baseUrl(),
        "deepseek/deepseek-v3.2",
        10,
        0,
        0,
        0,
        50000,
        telemetry,
        json,
        executor);
  }

  Object completion(Map<String, Object> message, String finish) {
    return Map.of(
        "id",
        "generation-fixture",
        "object",
        "chat.completion",
        "created",
        1,
        "model",
        "deepseek/deepseek-v3.2",
        "choices",
        List.of(Map.of("index", 0, "message", message, "finish_reason", finish)),
        "usage",
        Map.of("prompt_tokens", 20, "completion_tokens", 10, "total_tokens", 30));
  }

  @Test
  void plannerUsesOpenRouterPathModelAndCredentialAndParsesStructuredAnswer() {
    response =
        input ->
            completion(
                Map.of(
                    "role",
                    "assistant",
                    "content",
                    "{\"understoodGoal\":\"Goal\",\"tasks\":[\"Verify evidence\"]}"),
                "stop");
    var plan = client().plan(new VideoContext("source", "Goal", List.of()));
    assertEquals(List.of("Verify evidence"), plan.tasks());
    assertEquals(List.of("/api/v1/chat/completions"), paths);
    assertEquals(List.of("Bearer openrouter-fixture"), authorization);
    assertEquals("deepseek/deepseek-v3.2", requests.getFirst().path("model").asText());
    assertEquals("system", requests.getFirst().path("messages").get(0).path("role").asText());
  }

  @Test
  void toolCallsSendSpecificationsAndReturnExecutionResultsOnTheNextRound() {
    var count = new AtomicInteger();
    response =
        input ->
            count.incrementAndGet() == 1
                ? completion(
                    Map.of(
                        "role",
                        "assistant",
                        "tool_calls",
                        List.of(
                            Map.of(
                                "id",
                                "call_1",
                                "type",
                                "function",
                                "function",
                                Map.of(
                                    "name",
                                    "searchEvidence",
                                    "arguments",
                                    "{\"query\":\"stack\"}")))),
                    "tool_calls")
                : completion(Map.of("role", "assistant", "content", "Evidence found"), "stop");
    var tool =
        ToolSpecification.builder()
            .name("searchEvidence")
            .description("Find evidence")
            .parameters(
                JsonObjectSchema.builder().addStringProperty("query").required("query").build())
            .build();
    var calls = new AtomicInteger();
    String answer =
        client()
            .chatWithTools(
                "FOLLOW_UP_RETRIEVAL",
                "Search evidence",
                "Question",
                List.of(tool),
                input -> {
                  calls.incrementAndGet();
                  return "timestamp 1000";
                },
                3);
    assertEquals("Evidence found", answer);
    assertEquals(1, calls.get());
    assertEquals(
        "searchEvidence",
        requests.getFirst().path("tools").get(0).path("function").path("name").asText());
    JsonNode messages = requests.getLast().path("messages");
    JsonNode last = messages.get(messages.size() - 1);
    assertEquals("tool", last.path("role").asText());
    assertEquals("call_1", last.path("tool_call_id").asText());
    assertEquals("timestamp 1000", last.path("content").asText());
    assertEquals(2, paths.size());
  }

  @Test
  void embeddingsUseExplicitFloatEncodingAndOpenRouterModelId() {
    response =
        input -> Map.of("data", List.of(Map.of("index", 0, "embedding", List.of(0.25, -0.5))));
    var embedding = new EmbeddingUtils("openrouter-fixture", baseUrl(), "baai/bge-m3");
    assertEquals(List.of(0.25, -0.5), embedding.embed("Evidence"));
    assertEquals(List.of("/api/v1/embeddings"), paths);
    assertEquals(List.of("Bearer openrouter-fixture"), authorization);
    assertEquals("baai/bge-m3", requests.getFirst().path("model").asText());
    assertEquals("float", requests.getFirst().path("encoding_format").asText());
    assertEquals("Evidence", requests.getFirst().path("input").asText());
    assertNotEquals(
        EmbeddingUtils.schemaKey("baai-bge-m3", "1"),
        EmbeddingUtils.schemaKey("baai/bge-m3", "openrouter-1"));
    assertNotEquals(
        EmbeddingUtils.schemaKey("BAAI/bge-m3", "1"),
        EmbeddingUtils.schemaKey("baai/bge-m3", "openrouter-1"));
  }

  @Test
  void authenticationFailureDoesNotRetryPaidRequests() {
    status = 401;
    response = input -> Map.of("error", Map.of("code", 401, "message", "Invalid API key"));
    assertThrows(
        IllegalStateException.class,
        () -> client().plan(new VideoContext("source", "Goal", List.of())));
    assertEquals(1, requests.size());
  }

  @Test
  void embeddingErrorsCannotBecomeCachedVectors() {
    response = input -> Map.of("error", Map.of("code", 502, "message", "Provider failed"));
    var embedding = new EmbeddingUtils("openrouter-fixture", baseUrl(), "baai/bge-m3");
    assertThrows(IllegalStateException.class, () -> embedding.embed("Evidence"));
    response = input -> Map.of("data", List.of(Map.of("embedding", List.of(0, 0))));
    assertThrows(IllegalStateException.class, () -> embedding.embed("Evidence"));
  }

  @Test
  void reasoningOnlyLengthResponseIsAccountedAndNotRetried() {
    response =
        input ->
            completion(
                Map.of("role", "assistant", "content", "", "reasoning", "fixture"), "length");
    assertThrows(
        IllegalStateException.class,
        () -> client().plan(new VideoContext("source", "Goal", List.of())));
    assertEquals(1, requests.size());
    verify(telemetry)
        .modelCall(anyString(), anyString(), eq(""), anyDouble(), anyDouble(), anyLong(), any());
  }

  @Test
  void transientEmptyAnswerIsAccountedBeforeSuccessfulRetry() {
    var count = new AtomicInteger();
    response =
        input ->
            completion(
                Map.of(
                    "role",
                    "assistant",
                    "content",
                    count.incrementAndGet() == 1
                        ? ""
                        : "{\"understoodGoal\":\"Goal\",\"tasks\":[\"Verify evidence\"]}"),
                "stop");
    assertEquals(
        List.of("Verify evidence"),
        client().plan(new VideoContext("source", "Goal", List.of())).tasks());
    assertEquals(2, requests.size());
    verify(telemetry, times(2))
        .modelCall(
            anyString(), anyString(), anyString(), anyDouble(), anyDouble(), anyLong(), any());
  }

  @Test
  void truncatedJsonIsNotAcceptedEvenIfParseable() {
    response =
        input ->
            completion(
                Map.of(
                    "role",
                    "assistant",
                    "content",
                    "{\"understoodGoal\":\"Goal\",\"tasks\":[\"Verify evidence\"]}"),
                "length");
    assertThrows(
        IllegalStateException.class,
        () -> client().plan(new VideoContext("source", "Goal", List.of())));
    assertEquals(1, requests.size());
  }
}
