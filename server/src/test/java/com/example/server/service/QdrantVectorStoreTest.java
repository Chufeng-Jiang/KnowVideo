package com.example.server.service;

import static org.junit.jupiter.api.Assertions.*;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.example.server.dto.VideoChunk;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class QdrantVectorStoreTest {
  HttpServer server;
  int deleteStatus = 200;
  String deleteResponse = "{\"result\":true}";
  String url;
  final Map<String, JSONObject> points = new ConcurrentHashMap<>();
  final AtomicReference<JSONObject> query = new AtomicReference<>();
  final AtomicReference<JSONObject> deletion = new AtomicReference<>();

  @BeforeEach
  void start() throws Exception {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/collections/test",
        exchange -> {
          String path = exchange.getRequestURI().getPath();
          String text =
              new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
          String response = "{\"result\":true}";
          if (path.endsWith("/points/query")) {
            query.set(JSON.parseObject(text));
            var hits = new ArrayList<JSONObject>();
            // Return all schemas deliberately: the client also rejects legacy and mismatched
            // payloads.
            for (var point : points.values()) {
              var hit = new JSONObject(point);
              hit.put("score", 1d);
              hits.add(hit);
            }
            response = JSON.toJSONString(Map.of("result", Map.of("points", hits)));
          } else if (path.endsWith("/points/delete")) {
            deletion.set(JSON.parseObject(text));
            if (deleteStatus == 200) points.clear();
            response = deleteResponse;
          } else if (path.endsWith("/points")) {
            for (Object item : JSON.parseObject(text).getJSONArray("points")) {
              var point = (JSONObject) item;
              points.put(point.getString("id"), point);
            }
          } else {
            response =
                "{\"result\":{\"config\":{\"params\":{\"vectors\":{\"size\":2,\"distance\":\"Cosine\"}}}}}";
          }
          byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().set("Content-Type", "application/json");
          exchange.sendResponseHeaders(
              path.endsWith("/points/delete") ? deleteStatus : 200, bytes.length);
          exchange.getResponseBody().write(bytes);
          exchange.close();
        });
    server.start();
    url = "http://127.0.0.1:" + server.getAddress().getPort();
  }

  @AfterEach
  void stop() {
    server.stop(0);
  }

  QdrantVectorStore store(String model, String revision) {
    var store = new QdrantVectorStore(true, url, "", "test");
    store.configureSchema(model, revision);
    return store;
  }

  VideoChunk chunk(List<Double> vector) {
    return new VideoChunk(0, 1000, "summary", List.of(), List.of(), vector);
  }

  @Test
  void modelAndRevisionNamespacesHaveDistinctIdsAndFilteredSearches() {
    var a = store("model-a", "1");
    var b = store("model-b", "1");
    var c = store("model-a", "2");
    for (var store : List.of(a, b, c))
      assertEquals(1, store.upsert(7L, List.of(chunk(List.of(1d, 2d)))));
    assertEquals(3, points.size());
    for (var store : List.of(a, b, c)) {
      assertEquals(1, store.search(7L, List.of(1d, 2d), 3).size());
      var filters = query.get().getJSONObject("filter").getJSONArray("must");
      assertEquals(2, filters.size());
      assertEquals("mediaId", filters.getJSONObject(0).getString("key"));
      assertEquals(7L, filters.getJSONObject(0).getJSONObject("match").getLongValue("value"));
      assertEquals("schema", filters.getJSONObject(1).getString("key"));
    }
    a.deleteMedia(7L);
    assertEquals(1, deletion.get().getJSONObject("filter").getJSONArray("must").size());
    assertTrue(points.isEmpty());
  }

  @Test
  void legacyUnversionedPointsAreNeverUsed() {
    var legacy = new JSONObject();
    legacy.put("id", "legacy");
    legacy.put("payload", Map.of("mediaId", 7, "startMs", 0, "endMs", 1000));
    points.put("legacy", legacy);
    assertTrue(store("model", "1").search(7L, List.of(1d, 2d), 3).isEmpty());
  }

  @Test
  void invalidAndMixedDimensionVectorsAreRejectedBeforeUpload() {
    var store = store("model", "1");
    assertEquals(
        0,
        store.upsert(
            7L, List.of(chunk(List.of()), chunk(List.of(Double.NaN)), chunk(List.of(0d, 0d)))));
    assertThrows(
        IllegalStateException.class,
        () -> store.upsert(7L, List.of(chunk(List.of(1d, 2d)), chunk(List.of(1d)))));
    assertTrue(points.isEmpty());
  }

  @Test
  void cachedCollectionMetadataStillChecksDimensions() {
    var store = store("model", "1");
    store.upsert(7L, List.of(chunk(List.of(1d, 2d))));
    assertThrows(IllegalStateException.class, () -> store.search(7L, List.of(1d, 2d, 3d), 3));
  }

  @Test
  void expiredExecutionBudgetPreventsNetworkCalls() throws Exception {
    var store = store("model", "1");
    try (var budget = AgentExecutionBudget.open(1)) {
      Thread.sleep(10);
      assertThrows(IllegalStateException.class, () -> store.search(7L, List.of(1d, 2d), 3));
    }
    assertNull(query.get());
  }

  @Test
  void deletingAbsentCollectionIsIdempotentAndInvalidatesCachedMetadata() {
    var store = store("model", "1");
    store.upsert(7L, List.of(chunk(List.of(1d, 2d))));
    deleteStatus = 404;
    deleteResponse = "{\"status\":{\"error\":\"Not found: Collection `test` doesn't exist!\"}}";
    assertDoesNotThrow(() -> store.deleteMedia(7L));
    assertDoesNotThrow(() -> store.deleteMedia(7L));
    assertEquals(
        false,
        org.springframework.test.util.ReflectionTestUtils.getField(store, "collectionReady")
                instanceof java.util.concurrent.atomic.AtomicBoolean ready
            && ready.get());
  }

  @Test
  void deletionDoesNotHideOtherFailures() {
    var store = store("model", "1");
    for (int status : List.of(401, 403, 429, 500)) {
      deleteStatus = status;
      deleteResponse = "{\"status\":{\"error\":\"Not found: Collection `test` doesn't exist!\"}}";
      assertThrows(IllegalStateException.class, () -> store.deleteMedia(7L));
    }
    deleteStatus = 404;
    for (String body :
        List.of(
            "Not Found",
            "{}",
            "{\"status\":{\"error\":\"Not found: Collection `other` doesn't exist!\"}}")) {
      deleteResponse = body;
      assertThrows(IllegalStateException.class, () -> store.deleteMedia(7L));
    }
  }
}
