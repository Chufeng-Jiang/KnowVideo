package com.example.server.service;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.example.server.dto.VideoChunk;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class QdrantVectorStore {

  private static final Logger log = LoggerFactory.getLogger(QdrantVectorStore.class);
  private static final MediaType JSON_MEDIA_TYPE =
      MediaType.parse("application/json; charset=utf-8");

  private final boolean enabled;
  private final String baseUrl;
  private final String apiKey;
  private final String collection;
  private final AtomicBoolean collectionReady = new AtomicBoolean();
  private volatile int collectionDimensions;
  private final OkHttpClient client =
      new OkHttpClient.Builder()
          .connectTimeout(3, TimeUnit.SECONDS)
          .readTimeout(10, TimeUnit.SECONDS)
          .build();

  public QdrantVectorStore(
      @Value("${vector.qdrant.enabled:true}") boolean enabled,
      @Value("${vector.qdrant.url:http://localhost:6333}") String baseUrl,
      @Value("${vector.qdrant.api-key:}") String apiKey,
      @Value("${vector.qdrant.collection:video_chunks}") String collection) {
    if (!collection.matches("[A-Za-z0-9_-]{1,128}")) {
      throw new IllegalArgumentException("Qdrant collection name is invalid");
    }
    this.enabled = enabled;
    this.baseUrl = baseUrl.replaceAll("/+$", "");
    this.apiKey = apiKey;
    this.collection = collection;
  }

  private String schema = "chunks:v2";

  @org.springframework.beans.factory.annotation.Autowired
  void configureSchema(
      @Value("${ai.embedding.model}") String model,
      @Value("${ai.embedding.revision:1}") String revision) {
    schema = com.example.server.utils.EmbeddingUtils.schemaKey(model, revision);
  }

  public int upsert(Long mediaId, List<VideoChunk> chunks) {
    if (!enabled) return 0;
    List<VideoChunk> vectorized =
        chunks.stream()
            .filter(
                chunk ->
                    !VideoChunkingService.embeddingInput(chunk).isBlank()
                        && com.example.server.utils.EmbeddingUtils.validVector(chunk.embedding()))
            .toList();
    if (vectorized.isEmpty()) return 0;
    try {
      int size = vectorized.get(0).embedding().size();
      if (vectorized.stream().anyMatch(c -> c.embedding().size() != size))
        throw new IllegalArgumentException("Mixed embedding dimensions");
      ensureCollection(size);
      JSONArray points = new JSONArray();
      for (VideoChunk chunk : vectorized) {
        JSONObject payload = new JSONObject();
        payload.put("mediaId", mediaId);
        payload.put("schema", schema);
        payload.put("startMs", chunk.startTime());
        payload.put("endMs", chunk.endTime());

        JSONObject point = new JSONObject();
        point.put("id", pointId(mediaId, chunk));
        point.put("vector", chunk.embedding());
        point.put("payload", payload);
        points.add(point);
      }
      JSONObject body = new JSONObject();
      body.put("points", points);
      execute(
          new Request.Builder()
              .url(baseUrl + "/collections/" + collection + "/points?wait=true")
              .put(RequestBody.create(body.toString(), JSON_MEDIA_TYPE)));
      return points.size();
    } catch (RuntimeException e) {
      collectionReady.set(false);
      throw new IllegalStateException("Failed to write chunk vectors to Qdrant", e);
    }
  }

  public List<VectorHit> search(Long mediaId, List<Double> queryEmbedding, int limit) {
    if (!enabled || queryEmbedding.isEmpty()) return List.of();
    try {
      ensureCollection(queryEmbedding.size());
      JSONObject match = new JSONObject();
      match.put("value", mediaId);
      JSONObject condition = new JSONObject();
      condition.put("key", "mediaId");
      condition.put("match", match);
      JSONObject filter = new JSONObject();
      JSONObject versionMatch = new JSONObject();
      versionMatch.put("value", schema);
      JSONObject versionCondition = new JSONObject();
      versionCondition.put("key", "schema");
      versionCondition.put("match", versionMatch);
      filter.put("must", List.of(condition, versionCondition));

      JSONObject body = new JSONObject();
      body.put("query", queryEmbedding);
      body.put("filter", filter);
      body.put("limit", limit);
      body.put("with_payload", true);
      String response =
          execute(
              new Request.Builder()
                  .url(baseUrl + "/collections/" + collection + "/points/query")
                  .post(RequestBody.create(body.toString(), JSON_MEDIA_TYPE)));

      JSONObject result = JSON.parseObject(response).getJSONObject("result");
      JSONArray points = result == null ? null : result.getJSONArray("points");
      if (points == null) return List.of();
      List<VectorHit> hits = new ArrayList<>(points.size());
      for (int i = 0; i < points.size(); i++) {
        JSONObject point = points.getJSONObject(i);
        JSONObject payload = point.getJSONObject("payload");
        if (payload == null || !schema.equals(payload.getString("schema"))) continue;
        hits.add(
            new VectorHit(
                payload.getLongValue("startMs"),
                payload.getLongValue("endMs"),
                point.getDoubleValue("score")));
      }
      return hits;
    } catch (RuntimeException e) {
      collectionReady.set(false);
      throw new IllegalStateException("Qdrant semantic search failed", e);
    }
  }

  public void deleteMedia(Long mediaId) {
    if (!enabled) return;
    try {
      JSONObject match = new JSONObject();
      match.put("value", mediaId);
      JSONObject condition = new JSONObject();
      condition.put("key", "mediaId");
      condition.put("match", match);
      JSONObject filter = new JSONObject();
      filter.put("must", List.of(condition));
      JSONObject body = new JSONObject();
      body.put("filter", filter);
      execute(
          new Request.Builder()
              .url(baseUrl + "/collections/" + collection + "/points/delete?wait=true")
              .post(RequestBody.create(body.toString(), JSON_MEDIA_TYPE)),
          true);
    } catch (RuntimeException e) {
      throw new IllegalStateException("Qdrant cleanup failed", e);
    }
  }

  private void ensureCollection(int vectorSize) {
    if (collectionReady.get()) {
      if (collectionDimensions != vectorSize)
        throw new IllegalArgumentException("Embedding dimension changed");
      return;
    }
    synchronized (collectionReady) {
      if (collectionReady.get()) {
        if (collectionDimensions != vectorSize)
          throw new IllegalArgumentException("Embedding dimension changed");
        return;
      }
      Request.Builder lookup = request(baseUrl + "/collections/" + collection).get();
      try (Response response = budgetedCall(lookup.build()).execute()) {
        if (response.isSuccessful()) {
          var vectors =
              JSON.parseObject(response.body().string())
                  .getJSONObject("result")
                  .getJSONObject("config")
                  .getJSONObject("params")
                  .getJSONObject("vectors");
          if (vectors == null
              || vectors.getIntValue("size") != vectorSize
              || !"Cosine".equalsIgnoreCase(vectors.getString("distance")))
            throw new IllegalStateException("Qdrant collection dimension or distance mismatch");
          collectionDimensions = vectorSize;
          collectionReady.set(true);
          return;
        }
        if (response.code() != 404) {
          throw new IllegalStateException("Qdrant collection lookup failed: " + response.code());
        }
      } catch (Exception e) {
        throw new IllegalStateException("Qdrant collection lookup failed", e);
      }

      JSONObject vectors = new JSONObject();
      vectors.put("size", vectorSize);
      vectors.put("distance", "Cosine");
      JSONObject body = new JSONObject();
      body.put("vectors", vectors);
      execute(
          request(baseUrl + "/collections/" + collection)
              .put(RequestBody.create(body.toString(), JSON_MEDIA_TYPE)));
      collectionDimensions = vectorSize;
      collectionReady.set(true);
    }
  }

  private okhttp3.Call budgetedCall(Request request) {
    var call = client.newCall(request);
    call.timeout()
        .timeout(Math.min(10_000L, AgentExecutionBudget.remainingMillis()), TimeUnit.MILLISECONDS);
    return call;
  }

  private String execute(Request.Builder request) {
    return execute(request, false);
  }

  private boolean missingCollection(String body) {
    try {
      JSONObject status = JSON.parseObject(body).getJSONObject("status");
      return status != null
          && ("Not found: Collection `" + collection + "` doesn't exist!")
              .equals(status.getString("error"));
    } catch (RuntimeException malformedResponse) {
      return false;
    }
  }

  private String execute(Request.Builder request, boolean deletingMedia) {
    try (Response response = budgetedCall(withApiKey(request).build()).execute()) {
      String body = response.body() == null ? "" : response.body().string();
      // Deletion is complete if the collection itself is absent. Do not hide unrelated
      // 404s, authentication failures, or failures from search/upsert.
      if (deletingMedia && response.code() == 404 && missingCollection(body)) {
        collectionReady.set(false);
        return body;
      }
      if (!response.isSuccessful()) {
        throw new IllegalStateException("Qdrant API failed: " + response.code() + " " + body);
      }
      return body;
    } catch (Exception e) {
      throw new IllegalStateException("Qdrant request failed", e);
    }
  }

  private Request.Builder request(String url) {
    return withApiKey(new Request.Builder().url(url));
  }

  private Request.Builder withApiKey(Request.Builder request) {
    if (!apiKey.isBlank()) request.header("api-key", apiKey);
    return request;
  }

  private String pointId(Long mediaId, VideoChunk chunk) {
    String source = schema + ":" + mediaId + ":" + chunk.startTime() + ":" + chunk.endTime();
    return UUID.nameUUIDFromBytes(source.getBytes(StandardCharsets.UTF_8)).toString();
  }

  public record VectorHit(long startMs, long endMs, double score) {}
}
