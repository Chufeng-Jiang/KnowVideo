package com.example.server.utils;

import java.io.File;
import java.net.InetAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class YtDlpUtils {

  private static final Logger log = LoggerFactory.getLogger(YtDlpUtils.class);

  /** yt-dlp progress line, such as {@code [download] 58.1% of 11.17MiB at 164KiB/s ETA 00:29}. */
  private static final Pattern DOWNLOAD_PROGRESS = Pattern.compile("^\\[download]\\s+[\\d.]+% of ");

  private final String ytDlpPath;
  private final String ffmpegDir;
  private final String cookiesFile;
  private final String cookiesFromBrowser;
  private final MediaProcessRunner processes;

  public YtDlpUtils(
      @Value("${tool.ytdlp.path}") String ytDlpPath,
      @Value("${tool.ffmpeg.dir}") String ffmpegDir,
      @Value("${tool.ytdlp.cookies:}") String cookiesFile,
      @Value("${tool.ytdlp.cookies-from-browser:}") String cookiesFromBrowser,
      MediaProcessRunner processes) {
    this.ytDlpPath = ytDlpPath;
    this.ffmpegDir = ffmpegDir;
    this.cookiesFile = cookiesFile;
    this.cookiesFromBrowser = cookiesFromBrowser;
    this.processes = processes;
  }

  public File downloadVideo(String url) throws Exception {
    validatePublicHttpUrl(url);
    Path directory = Files.createTempDirectory("knowvedio-download-");
    Path outputPath = directory.resolve("source.mp4");
    Path logPath = Files.createTempFile("yt-dlp-", ".log");
    List<String> command = new ArrayList<>();
    command.add(ytDlpPath);
    command.add("--no-playlist");
    command.add("--socket-timeout");
    command.add("30");
    command.add("--retries");
    command.add("10");
    // Configure fragment retries separately. They default to --retries, but HLS/DASH failures
    // involve
    // repeated disconnects of individual fragments rather than the whole file; allow enough retries
    // explicitly.
    command.add("--fragment-retries");
    command.add("10");
    command.add("--max-filesize");
    command.add("2048M");
    // Prefer broadly compatible H.264/AVC + AAC. Simply remuxing AV1 into MP4
    // still fails in Safari on some macOS/hardware combinations.
    //
    // Reduce resolution and frame rate in stages. Analysis uses keyframes and audio; 4K at 60fps
    // adds no benefit
    // but can increase size almost tenfold and trigger disconnects (observed: a 386MB Bilibili 4K
    // source disconnected after 25MB).
    // Try <=1080p and <=30fps, then <=1080p, then the original selection so sources without
    // lower-quality streams remain downloadable.
    command.add("-f");
    command.add(
        "bv*[vcodec^=avc1][ext=mp4][height<=1080][fps<=30]+ba[acodec^=mp4a][ext=m4a]"
            + "/bv*[vcodec^=avc1][ext=mp4][height<=1080]+ba[acodec^=mp4a][ext=m4a]"
            + "/b[vcodec^=avc1][ext=mp4][height<=1080]"
            + "/bv*[vcodec^=avc1][ext=mp4]+ba[acodec^=mp4a][ext=m4a]"
            + "/b[vcodec^=avc1][ext=mp4]");
    command.add("--merge-output-format");
    command.add("mp4");
    command.add("--recode-video");
    command.add("mp4");
    if (ffmpegDir != null && !ffmpegDir.isBlank()) {
      command.add("--ffmpeg-location");
      command.add(ffmpegDir);
    }
    appendCookieArgs(command);
    command.add("-o");
    command.add(outputPath.toString());
    command.add(url);

    try {
      ProcessBuilder process =
          new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(logPath.toFile());
      if (processes.run(process, Duration.ofMinutes(30)) != 0 || !Files.isRegularFile(outputPath)) {
        StringBuilder tail = new StringBuilder();
        try (var lines = Files.lines(logPath)) {
          lines
              .filter(l -> !DOWNLOAD_PROGRESS.matcher(l.trim()).find())
              .forEach(
                  line -> {
                    tail.append(line).append((char) 10);
                    if (tail.length() > 4000) tail.delete(0, tail.length() - 4000);
                  });
        }
        String logs = tail.toString();
        throw new IllegalStateException("yt-dlp download failed: " + recentLogs(logs));
      }
      log.info(
          "url_video_downloaded host={} bytes={}",
          URI.create(url).getHost(),
          Files.size(outputPath));
      Path result = directory.resolveSibling(UUID.randomUUID() + ".mp4");
      Files.move(outputPath, result);
      return result.toFile();
    } catch (Exception e) {
      if (e instanceof InterruptedException) Thread.currentThread().interrupt();
      Files.deleteIfExists(outputPath);
      throw e;
    } finally {
      Files.deleteIfExists(logPath);
      try (var paths = Files.walk(directory)) {
        for (Path p : paths.sorted(java.util.Comparator.reverseOrder()).toList())
          Files.deleteIfExists(p);
      }
    }
  }

  /**
   * Some sites (observed on Bilibili) return HTTP 412 without a login session. User-Agent or a
   * manually constructed buvid3 is insufficient; real browser session cookies are required. Cookie
   * sources are mutually exclusive. Prefer an explicit cookie file for predictable unattended
   * server use, avoiding access to browser stores (macOS may require interactive Keychain
   * authorization).
   */
  private void appendCookieArgs(List<String> command) {
    if (cookiesFile != null && !cookiesFile.isBlank()) {
      command.add("--cookies");
      command.add(cookiesFile);
      return;
    }
    if (cookiesFromBrowser != null && !cookiesFromBrowser.isBlank()) {
      command.add("--cookies-from-browser");
      command.add(cookiesFromBrowser);
    }
  }

  private void validatePublicHttpUrl(String value) throws Exception {
    URI uri = URI.create(value);
    String scheme = uri.getScheme();
    String host = uri.getHost();
    if (host == null || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
      throw new IllegalArgumentException("Only valid public HTTP/HTTPS video URLs are supported");
    }
    InetAddress[] resolved = InetAddress.getAllByName(host);
    if (resolved.length == 0) {
      throw new IllegalArgumentException("Cannot resolve the video URL hostname");
    }
    for (InetAddress address : resolved) {
      if (isDisallowedAddress(address)) {
        throw new IllegalArgumentException(
            "Local, private, and reserved network addresses are not allowed");
      }
    }
    // This is best-effort application-layer validation (defense in depth). The yt-dlp subprocess
    // resolves the hostname
    // again and may follow 302 redirects, creating DNS-rebinding and private-network redirect
    // TOCTOU risks that string checks or initial DNS resolution cannot fully prevent. Production
    // deployments need network-layer
    // egress controls (allowlists, separate network namespaces, or an egress proxy) to prevent
    // SSRF.
  }

  /**
   * Block server-side access to loopback, any-local, link-local (including 169.254.169.254
   * metadata), RFC1918, IPv6 ULA, carrier-grade NAT, multicast, and reserved addresses.
   */
  private boolean isDisallowedAddress(InetAddress address) {
    if (address.isAnyLocalAddress() // 0.0.0.0 / ::
        || address.isLoopbackAddress() // 127.0.0.0/8 / ::1
        || address.isLinkLocalAddress() // 169.254.0.0/16 (including metadata endpoints) / fe80::/10
        || address.isSiteLocalAddress() // 10/8、172.16/12、192.168/16
        || address.isMulticastAddress()) {
      return true;
    }
    byte[] bytes = address.getAddress();
    if (bytes.length == 4) {
      int first = bytes[0] & 0xFF;
      int second = bytes[1] & 0xFF;
      if (first == 0) return true; // 0.0.0.0/8: this network
      if (first == 100 && second >= 64 && second <= 127)
        return true; // 100.64.0.0/10 carrier-grade NAT
      if (first == 169 && second == 254) return true; // 169.254.0.0/16 fallback
      return first >= 240; // 240.0.0.0/4 reserved range
    }
    if (bytes.length == 16) {
      return (bytes[0] & 0xFE) == 0xFC; // fc00::/7 IPv6 unique local addresses (ULA)
    }
    return false;
  }

  /**
   * yt-dlp refreshes progress with \r; a large download may emit hundreds of lines, pushing the
   * actual error outside a simple tail window (observed: only [download] percentages remained).
   * Remove progress lines before truncating; if nothing remains, return the original log to retain
   * context.
   */
  private String recentLogs(String logs) {
    String cleaned =
        logs.lines()
            .filter(line -> !DOWNLOAD_PROGRESS.matcher(line.trim()).find())
            .collect(Collectors.joining("\n"));
    return tail(cleaned.isBlank() ? logs : cleaned, 2_000);
  }

  private String tail(String value, int maxLength) {
    return value.length() <= maxLength ? value : value.substring(value.length() - maxLength);
  }
}
