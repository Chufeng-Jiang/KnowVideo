package com.example.server.utils;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.mock.env.MockEnvironment;

class OpenRouterConfigurationTest {
  MockEnvironment environment() throws Exception {
    var properties = new Properties();
    try (var input = getClass().getResourceAsStream("/application.properties")) {
      properties.load(input);
    }
    var environment = new MockEnvironment().withProperty("OPENROUTER_API_KEY", "router-key");
    environment
        .getPropertySources()
        .addLast(new PropertiesPropertySource("application", properties));
    return environment;
  }

  @Test
  void defaultGatewayCredentialIsSharedByChatEmbeddingsAndSpeech() throws Exception {
    var env = environment();
    assertEquals("router-key", env.getRequiredProperty("ai.llm.api-key"));
    assertEquals("router-key", env.getRequiredProperty("ai.embedding.api-key"));
    assertEquals("router-key", env.getRequiredProperty("ai.asr.api-key"));
    assertEquals("https://openrouter.ai/api/v1", env.getRequiredProperty("ai.llm.base-url"));
    assertEquals(
        env.getRequiredProperty("ai.llm.base-url"),
        env.getRequiredProperty("ai.embedding.base-url"));
    assertEquals("deepseek/deepseek-v3.2", env.getRequiredProperty("ai.llm.model"));
    assertEquals("baai/bge-m3", env.getRequiredProperty("ai.embedding.model"));
    assertEquals("https://openrouter.ai/api/v1", env.getRequiredProperty("ai.asr.base-url"));
    assertEquals("openai/whisper-large-v3-turbo", env.getRequiredProperty("ai.asr.model"));
    assertEquals("openrouter-1", env.getRequiredProperty("ai.embedding.revision"));
    assertEquals("video_chunks_openrouter", env.getRequiredProperty("vector.qdrant.collection"));
  }

  @Test
  void environmentOverridesAllClientsAndTheSpeechModel() throws Exception {
    var env =
        environment()
            .withProperty("OPENROUTER_BASE_URL", "http://localhost:1234/api/v1")
            .withProperty("OPENROUTER_LLM_MODEL", "provider/chat-model")
            .withProperty("OPENROUTER_ASR_MODEL", "provider/speech-model")
            .withProperty("OPENROUTER_EMBEDDING_MODEL", "provider/embedding-model")
            .withProperty("OPENROUTER_QDRANT_COLLECTION", "new_vectors")
            .withProperty("EMBEDDING_REVISION", "2");
    assertEquals("http://localhost:1234/api/v1", env.getRequiredProperty("ai.llm.base-url"));
    assertEquals("http://localhost:1234/api/v1", env.getRequiredProperty("ai.embedding.base-url"));
    assertEquals("http://localhost:1234/api/v1", env.getRequiredProperty("ai.asr.base-url"));
    assertEquals("provider/speech-model", env.getRequiredProperty("ai.asr.model"));
    assertEquals("provider/chat-model", env.getRequiredProperty("ai.llm.model"));
    assertEquals("provider/embedding-model", env.getRequiredProperty("ai.embedding.model"));
    assertEquals("new_vectors", env.getRequiredProperty("vector.qdrant.collection"));
    assertEquals("2", env.getRequiredProperty("ai.embedding.revision"));
    assertEquals("router-key", env.getRequiredProperty("ai.asr.api-key"));
  }
}
