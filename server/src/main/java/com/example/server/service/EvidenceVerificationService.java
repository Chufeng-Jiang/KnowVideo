package com.example.server.service;

import com.example.server.dto.AnalysisResult;
import com.example.server.dto.VideoContext;
import java.util.Locale;
import org.springframework.stereotype.Service;

@Service
public class EvidenceVerificationService {

  public boolean timestampCovered(VideoContext context, AnalysisResult.Evidence evidence) {
    return context != null
        && evidence != null
        && context.segments().stream()
            .anyMatch(segment -> containsTimestamp(segment, evidence.timestampMs()));
  }

  public boolean supported(VideoContext context, AnalysisResult.Evidence evidence) {
    if (context == null || evidence == null || evidence.content().isBlank()) return false;
    String source = evidence.source().toUpperCase(Locale.ROOT);
    // Enforce the model-output contract, not a substring of an invented source.
    if (!source.equals("ASR") && !source.equals("OCR") && !source.equals("ASR+OCR")) return false;

    return context.segments().stream()
        .filter(s -> containsTimestamp(s, evidence.timestampMs()))
        .anyMatch(
            s -> {
              String text = evidence.content();
              boolean speech = textMatches(text, s.transcript());
              boolean visual = s.ocrTexts().stream().anyMatch(frame -> textMatches(text, frame));
              if (source.equals("ASR")) return speech;
              if (source.equals("OCR")) return visual;
              if (speech && visual) return true;
              String[] quotes = text.split(" / ", 2);
              return quotes.length == 2
                  && textMatches(quotes[0], s.transcript())
                  && s.ocrTexts().stream().anyMatch(frame -> textMatches(quotes[1], frame));
            });
  }

  public boolean supportsClaim(
      VideoContext context, String claim, AnalysisResult.Evidence evidence) {
    var verdict = check(context, claim, evidence);
    return verdict == Verdict.DIRECT || verdict == Verdict.UNVERIFIED;
  }

  enum Verdict {
    MISSING,
    CONTRADICTED,
    UNVERIFIED,
    MODEL_REVIEWED,
    DIRECT
  }

  Verdict check(VideoContext context, String claim, AnalysisResult.Evidence evidence) {
    return check(context, claim, evidence, e -> supported(context, e));
  }

  private Verdict check(
      VideoContext context,
      String claim,
      AnalysisResult.Evidence evidence,
      java.util.function.Predicate<AnalysisResult.Evidence> matches) {
    String c = quoteText(claim);
    if (evidence == null
        || c.isEmpty()
        || !c.equals(quoteText(evidence.claim()))
        || !matches.test(evidence)) return Verdict.MISSING;
    var quote = quoteText(evidence.content());
    if (c.equals(quote))
      return clipped(context, evidence, c) ? Verdict.CONTRADICTED : Verdict.DIRECT;
    if (contradicts(normalize(c), normalize(quote))) return Verdict.CONTRADICTED;
    // A linked quotation is not proof of a paraphrase.
    return Verdict.UNVERIFIED;
  }

  // A literal substring can still omit the negation immediately before it.
  private boolean clipped(VideoContext context, AnalysisResult.Evidence e, String claim) {
    return context.segments().stream()
        .filter(s -> containsTimestamp(s, e.timestampMs()))
        .flatMap(
            s ->
                switch (e.source().toUpperCase(Locale.ROOT)) {
                  case "ASR" -> java.util.stream.Stream.of(s.transcript());
                  case "OCR" -> s.ocrTexts().stream();
                  default ->
                      java.util.stream.Stream.concat(
                          java.util.stream.Stream.of(s.transcript()), s.ocrTexts().stream());
                })
        .map(this::quoteText)
        .map(
            t ->
                t.replaceAll("\\b([a-z]+)n['’]t\\b", "$1 not")
                    .replaceAll("\\bcannot\\b", "can not"))
        .anyMatch(
            t ->
                java.util.regex.Pattern.compile(
                        "(?<![\\p{IsLatin}\\p{N}_])(?:not|never|without|prohibit)\\s+"
                            + java.util.regex.Pattern.quote(claim)
                            + "(?![\\p{IsLatin}\\p{N}_])")
                    .matcher(t)
                    .find());
  }

  private boolean containsTimestamp(VideoContext.VideoSegment segment, long timestampMs) {
    return timestampMs >= segment.startMs() && timestampMs < segment.endMs();
  }

  // Conservative contradiction guard. Textual matches alone cannot prove entailment.
  private static final java.util.regex.Pattern NUMBER =
      java.util.regex.Pattern.compile(
          "[+-]?\\d+(?:[.,]\\d+)*(?:%|yuan|x|milliseconds?|seconds?|minutes?|hours?|years?|months?|frames?|gb|mb|hz|fps)?");

  private java.util.List<String> numbers(String text) {
    return NUMBER.matcher(text).results().map(java.util.regex.MatchResult::group).toList();
  }

  private boolean contradicts(String claim, String quote) {
    var values = numbers(claim);
    if (!values.isEmpty() && !numbers(quote).containsAll(values)) return true;
    if (values.size() > 1 && !values.equals(numbers(quote))) return true;
    if (claim.length() == quote.length()
        && java.util.Arrays.equals(
            claim.codePoints().sorted().toArray(), quote.codePoints().sorted().toArray()))
      return true;
    String polarity =
        "notyet|already|not|never|without|prohibits?|allows?|may|certainly|must|can|need";
    if (claim.replaceAll(polarity, "").equals(quote.replaceAll(polarity, ""))) return true;
    for (var pair : OPPOSITES) {
      int left = direction(pair, claim), right = direction(pair, quote);
      if (left * right < 0) return true;
    }
    return false;
  }

  private static int direction(java.util.regex.Pattern[] pair, String text) {
    return (pair[0].matcher(text).find() ? 1 : 0) - (pair[1].matcher(text).find() ? 1 : 0);
  }

  private static final java.util.List<java.util.regex.Pattern[]> OPPOSITES =
      java.util.stream.Stream.of(
              "growth|grow|increase|improve|rise|raise|above|enlarge|ahead:decrease|decline|reduce|fall|drop|below|shrink|behind",
              "delay|postpone:onschedule|early",
              "clos|suspend|cancel|disable:open|resum|asusual|enable",
              "support|infavor:against|oppose",
              "profit:loss",
              "delete|remove:retain|keep",
              "leftside:rightside",
              "free:charged|paid",
              "pass|approve:reject",
              "success|succeed:failure|fail",
              "allow:prohibit",
              "ascending:descending")
          .map(
              s ->
                  java.util.Arrays.stream(s.split(":"))
                      .map(java.util.regex.Pattern::compile)
                      .toArray(java.util.regex.Pattern[]::new))
          .toList();

  private boolean textMatches(String evidence, String candidate) {
    String normalizedEvidence = quoteText(evidence);
    String normalizedCandidate = quoteText(candidate);
    return !normalizedEvidence.isEmpty()
        && !normalizedCandidate.isEmpty()
        && java.util.regex.Pattern.compile(
                "(?<![\\p{IsLatin}\\p{N}_])"
                    + java.util.regex.Pattern.quote(normalizedEvidence)
                    + "(?![\\p{IsLatin}\\p{N}_])")
            .matcher(normalizedCandidate)
            .find()
        && numbers(normalize(candidate)).containsAll(numbers(normalize(evidence)));
  }

  // Preserve word boundaries for quotations; compact normalization is only for numeric rules.
  private String quoteText(String value) {
    return value == null
        ? ""
        : java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFKC)
            .toLowerCase(Locale.ROOT)
            .replace('\u2019', '\'')
            .replace('\u2212', '-')
            .replaceAll("[\\s\\uFF0C\\u3002\\uFF01\\uFF1F\\u3001\\uFF1B\\uFF1A,!?;:]+", " ")
            .trim();
  }

  private String normalize(String value) {
    return value == null
        ? ""
        : java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFKC)
            .toLowerCase(Locale.ROOT)
            .replace('−', '-')
            .replaceAll("[\\s，。！？、；：,!?;:]+", " ")
            .replace(" ", "");
  }

  Verdict assess(
      VideoContext context,
      String claim,
      AnalysisResult result,
      com.example.server.dto.AgentState.CriticResult critique) {
    return assess(claim, result.evidence(), critique, e -> check(context, claim, e));
  }

  private Verdict assess(
      String claim,
      java.util.List<AnalysisResult.Evidence> citations,
      com.example.server.dto.AgentState.CriticResult critique,
      java.util.function.Function<AnalysisResult.Evidence, Verdict> checker) {
    var checks =
        critique == null
            ? java.util.List.<com.example.server.dto.AgentState.ClaimCheck>of()
            : critique.claimChecks().stream().filter(v -> claim.equals(v.claim())).toList();
    Verdict best = Verdict.MISSING;
    for (var citation : citations) {
      Verdict local = checker.apply(citation);
      if (local == Verdict.MISSING) continue;
      if (local == Verdict.CONTRADICTED) return local;
      if (local == Verdict.DIRECT) best = local;
      else if (best == Verdict.MISSING) best = Verdict.UNVERIFIED;
    }
    if (best == Verdict.MISSING || checks.isEmpty()) return best;
    if (checks.size() != 1) return Verdict.UNVERIFIED;
    var review = checks.getFirst();
    if (review.timestampMs() == null
        || review.rationale() == null
        || review.rationale().isBlank()
        || citations.stream()
            .noneMatch(
                e ->
                    e.timestampMs() == review.timestampMs()
                        && (checker.apply(e) == Verdict.DIRECT
                            || checker.apply(e) == Verdict.UNVERIFIED))) return Verdict.UNVERIFIED;
    if ("CONTRADICTED".equals(review.verdict())) return Verdict.CONTRADICTED;
    if (!"ENTAILED".equals(review.verdict())) return Verdict.UNVERIFIED;
    return best == Verdict.DIRECT ? best : Verdict.MODEL_REVIEWED;
  }

  // One evaluation owns this cache; no results survive a context or report change.
  Verification verify(
      VideoContext context,
      AnalysisResult result,
      com.example.server.dto.AgentState.CriticResult critique) {
    if (result == null || result.evidence().isEmpty()) {
      var verdicts =
          result == null
              ? java.util.List.<Verdict>of()
              : result.conclusions().stream().map(c -> Verdict.MISSING).toList();
      return new Verification(0, 0, verdicts);
    }
    var matches = new java.util.HashMap<AnalysisResult.Evidence, Boolean>();
    var covered = new java.util.HashMap<AnalysisResult.Evidence, Boolean>();
    var checks = new java.util.HashMap<AnalysisResult.Evidence, Verdict>();
    var byClaim = new java.util.HashMap<String, java.util.List<AnalysisResult.Evidence>>();
    long matchedCount = 0, coveredCount = 0;
    for (var evidence : result.evidence()) {
      if (matches.computeIfAbsent(evidence, e -> supported(context, e))) matchedCount++;
      if (covered.computeIfAbsent(evidence, e -> timestampCovered(context, e))) coveredCount++;
      byClaim
          .computeIfAbsent(quoteText(evidence.claim()), k -> new java.util.ArrayList<>())
          .add(evidence);
    }
    var verdicts =
        result.conclusions().stream()
            .map(
                claim -> {
                  var citations = byClaim.getOrDefault(quoteText(claim), java.util.List.of());
                  return assess(
                      claim,
                      citations,
                      critique,
                      evidence ->
                          checks.computeIfAbsent(
                              evidence, e -> check(context, claim, e, matches::get)));
                })
            .toList();
    return new Verification(
        (double) matchedCount / result.evidence().size(),
        (double) coveredCount / result.evidence().size(),
        verdicts);
  }

  record Verification(
      double citationMatchRate, double timestampCoverageRate, java.util.List<Verdict> verdicts) {}
}
