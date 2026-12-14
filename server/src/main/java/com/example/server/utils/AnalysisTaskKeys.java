package com.example.server.utils;

import com.example.server.dto.AnalysisMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.regex.Pattern;

public final class AnalysisTaskKeys {

  private static final Pattern MD5_PATTERN = Pattern.compile("[a-fA-F0-9]{32}");

  private AnalysisTaskKeys() {}

  public static String normalizeContentHash(Long mediaId, String contentHash) {
    if (contentHash != null && MD5_PATTERN.matcher(contentHash).matches()) {
      return contentHash.toLowerCase(Locale.ROOT);
    }
    return "media-" + mediaId;
  }

  public static String goalDigest(String goal) {
    if (goal == null || goal.isBlank()) {
      throw new IllegalArgumentException("analysis goal is required");
    }
    // Escape reserved prefixes only, preserving unambiguous historical keys.
    String value = goal.trim();
    if (value.contains("␟") || value.startsWith("v2:"))
      return sha256("v2:GENERAL:" + value.length() + ":" + value);
    return sha256(value);
  }

  /**
   * Mode-aware goal digest: task identity = (media record, goal, mode); reuse scope = (content,
   * goal, mode).
   *
   * <p>GENERAL delegates to {@link #goalDigest(String)}, preserving the digest except for reserved
   * prefixes and separators, maintaining compatibility with existing caches and keys. Other modes
   * include the mode name so identical goals use separate checkpoint, deduplication, and status
   * keys. Null uses GENERAL for safe handling of legacy messages and omitted arguments.
   */
  public static String goalDigest(String goal, AnalysisMode mode) {
    if (mode == null || mode == AnalysisMode.GENERAL) {
      return goalDigest(goal);
    }
    if (goal == null || goal.isBlank()) {
      throw new IllegalArgumentException("analysis goal is required");
    }
    // GENERAL escapes this namespace, including literal separators.
    return sha256(mode.name() + '␟' + goal.trim());
  }

  private static String sha256(String value) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is not available", e);
    }
  }

  public static String active(String contentHash, String goalDigest) {
    return "analysis:active:" + contentHash + ":" + goalDigest;
  }

  /** Submission, retry and revision ownership belongs to a media record, not shared content. */
  public static String mediaScope(Long mediaId) {
    return "media-" + mediaId;
  }

  public static String lock(String contentHash, String goalDigest) {
    return "lock:analysis:" + contentHash + ":" + goalDigest;
  }

  public static String completed(String contentScope, String goalDigest) {
    return "analysis:completed:" + contentScope + ":" + goalDigest;
  }

  public static String attempts(String contentScope, String goalDigest) {
    return "analysis:attempts:" + contentScope + ":" + goalDigest;
  }

  /**
   * Content preprocessing ownership key: identifies the mediaId that already produced this
   * VideoContext. ASR/OCR depends on video content, not the goal, so reuse by contentHash rather
   * than goal.
   */
  public static String contextOwner(String contentHash) {
    return "analysis:context-owner:" + contentHash;
  }

  /**
   * Content preprocessing lock: one consumer runs ASR/OCR for concurrent goals on the same video;
   * others wait and reuse it to save compute and provider quota.
   */
  public static String contextLock(String contentHash) {
    return "lock:analysis-context:" + contentHash;
  }
}
