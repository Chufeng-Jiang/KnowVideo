package com.example.server.dto;

import java.util.List;
import java.util.Objects;

/** Semantic and visual-text cues derived from a user question for video retrieval. */
public record VideoRetrievalIntent(
    String semanticQuery, List<String> keywords, List<String> visualKeywords) {
  public VideoRetrievalIntent {
    semanticQuery = semanticQuery == null ? "" : semanticQuery.trim();
    keywords = normalizeTerms(keywords);
    visualKeywords = normalizeTerms(visualKeywords);
  }

  private static List<String> normalizeTerms(List<String> terms) {
    if (terms == null) return List.of();
    return terms.stream()
        .filter(Objects::nonNull)
        .map(String::trim)
        .filter(term -> !term.isBlank())
        .distinct()
        .limit(16)
        .toList();
  }
}
