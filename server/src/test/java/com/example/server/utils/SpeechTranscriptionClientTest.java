package com.example.server.utils;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntFunction;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SpeechTranscriptionClientTest {
  @TempDir Path directory;
  HttpServer server;
  Path audio;
  final List<String> paths = new CopyOnWriteArrayList<>();
  final List<String> bodies = new CopyOnWriteArrayList<>();
  final List<String> headers = new CopyOnWriteArrayList<>();
  final AtomicInteger calls = new AtomicInteger();
  final CountDownLatch received = new CountDownLatch(1);
  final CountDownLatch release = new CountDownLatch(1);
  boolean block;
  IntFunction<Integer> status = ignored -> 200;
  String response = "{\"text\":\" Transcribed speech \"}";

  @BeforeEach
  void start() throws Exception {
    audio = directory.resolve("audio_000.mp3");
    Files.writeString(audio, "audio fixture bytes");
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/api/v1/audio/transcriptions",
        exchange -> {
          int number = calls.incrementAndGet();
          paths.add(exchange.getRequestURI().getPath());
          headers.add(exchange.getRequestHeaders().getFirst("Authorization"));
          headers.add(exchange.getRequestHeaders().getFirst("Content-Type"));
          bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
          received.countDown();
          if (block) {
            try {
              release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
          }
          byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
          try {
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status.apply(number), bytes.length);
            exchange.getResponseBody().write(bytes);
          } finally {
            exchange.close();
          }
        });
    server.start();
  }

  @AfterEach
  void stop() {
    release.countDown();
    server.stop(0);
  }

  SpeechTranscriptionClient client() {
    return new SpeechTranscriptionClient(
        "router-key",
        "http://127.0.0.1:" + server.getAddress().getPort() + "/api/v1/",
        "openai/whisper-large-v3-turbo");
  }

  @Test
  void localSilenceIsAcceptedOnlyWhenEnabled() {
    response = "{\"text\":\"\"}";
    assertThrows(IllegalStateException.class, () -> client().audioToText(audio.toString()));
    SpeechTranscriptionClient local = client();
    org.springframework.test.util.ReflectionTestUtils.setField(local, "allowEmpty", true);
    assertEquals("", local.audioToText(audio.toString()));
  }

  private String formField(String body, String name) {
    int header = body.indexOf("name=\"" + name + "\"");
    assertTrue(header >= 0, "Missing multipart field " + name);
    int value = body.indexOf("\r\n\r\n", header) + 4;
    return body.substring(value, body.indexOf("\r\n--", value));
  }

  @Test
  void uploadsMp3WithModelJsonFormatAndSharedOpenRouterCredential() {
    assertEquals("Transcribed speech", client().audioToText(audio.toString()));
    assertEquals(List.of("/api/v1/audio/transcriptions"), paths);
    assertEquals("Bearer router-key", headers.get(0));
    assertTrue(headers.get(1).startsWith("multipart/form-data; boundary="));
    String body = bodies.getFirst();
    assertTrue(body.contains("name=\"file\"; filename=\"audio_000.mp3\""));
    assertTrue(body.contains("Content-Type: audio/mpeg"));
    assertTrue(body.contains("audio fixture bytes"));
    assertEquals("openai/whisper-large-v3-turbo", formField(body, "model"));
    assertEquals("json", formField(body, "response_format"));
    assertEquals(1, calls.get());
  }

  @Test
  void authenticationCreditAndInvalidModelFailuresAreNotRetried() {
    for (int code : List.of(400, 401, 402, 404)) {
      int before = calls.get();
      status = ignored -> code;
      response = "{\"error\":{\"message\":\"Rejected\"}}";
      var error =
          assertThrows(
              IllegalArgumentException.class, () -> client().audioToText(audio.toString()));
      assertTrue(error.getMessage().contains(String.valueOf(code)));
      assertEquals(before + 1, calls.get());
    }
  }

  @Test
  void retriesRateLimitAndServerFailureBeforeAcceptingTranscription() {
    status = number -> number == 1 ? 429 : number == 2 ? 503 : 200;
    assertEquals("Transcribed speech", client().audioToText(audio.toString()));
    assertEquals(3, calls.get());
  }

  @Test
  void invalidAndEmptyResponsesCannotBeAcceptedAsTranscript() {
    for (String body :
        List.of("null", "{}", "{\"text\":42}", "{\"text\":\"  \"}", "{\"error\":{\"code\":502}}")) {
      response = body;
      int before = calls.get();
      assertThrows(IllegalStateException.class, () -> client().audioToText(audio.toString()));
      assertEquals(before + 1, calls.get());
    }
  }

  @Test
  void missingAudioDoesNotSendARequest() {
    assertThrows(
        IllegalStateException.class,
        () -> client().audioToText(directory.resolve("missing.mp3").toString()));
    assertEquals(0, calls.get());
  }

  @Test
  void cancellationStopsWaitingAndPreservesInterruptFlag() throws Exception {
    block = true;
    var error = new AtomicReference<Throwable>();
    var interrupted = new AtomicBoolean();
    var client = client();
    Thread caller =
        Thread.ofPlatform()
            .start(
                () -> {
                  try {
                    client.audioToText(audio.toString());
                  } catch (Throwable failure) {
                    error.set(failure);
                  } finally {
                    interrupted.set(Thread.currentThread().isInterrupted());
                  }
                });
    try {
      assertTrue(received.await(3, TimeUnit.SECONDS));
      caller.interrupt();
      caller.join(3000);
      assertFalse(caller.isAlive());
      assertInstanceOf(IllegalStateException.class, error.get());
      assertTrue(interrupted.get());
      assertEquals(1, calls.get());
    } finally {
      caller.interrupt();
      release.countDown();
      caller.join(3000);
    }
  }
}
