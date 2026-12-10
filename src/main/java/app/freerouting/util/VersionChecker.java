package app.freerouting.util;

import app.freerouting.logger.FRLogger;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.function.Consumer;

/**
 * VersionChecker retrieves the latest release information from GitHub in the background and logs a
 * message (and optionally invokes a callback) if a newer version of the application is available.
 */
public class VersionChecker implements Runnable {

  private static final String GITHUB_RELEASES_URL =
      "https://api.github.com/repos/freerouting/freerouting/releases/latest";
  private static final String DEFAULT_RELEASE_PAGE_URL =
      "https://github.com/freerouting/freerouting/releases/latest";

  /** Structured metadata emitted when a newer stable release is detected. */
  public record UpdateInfo(String currentVersion, String latestVersion, String releaseUrl) {}

  private final String currentVersion;
  private final HttpClient httpClient;
  private final Consumer<UpdateInfo> onUpdateAvailable;

  /**
   * Constructs a new VersionChecker with the specified current version and the default HttpClient.
   *
   * @param version the current version of the application (e.g. "1.2.3" or "v1.2.3")
   */
  public VersionChecker(String version) {
    this(version, createDefaultHttpClient(), null);
  }

  /**
   * Constructs a new VersionChecker with an optional callback invoked when a newer release exists.
   *
   * @param version the current version of the application
   * @param onUpdateAvailable optional callback invoked when {@code latest > current}
   */
  public VersionChecker(String version, Consumer<UpdateInfo> onUpdateAvailable) {
    this(version, createDefaultHttpClient(), onUpdateAvailable);
  }

  /**
   * Package-private constructor for dependency injection during testing.
   *
   * @param version the current version of the application (e.g. "1.2.3" or "v1.2.3")
   * @param httpClient the HttpClient to use for making requests
   */
  VersionChecker(String version, HttpClient httpClient) {
    this(version, httpClient, null);
  }

  VersionChecker(String version, HttpClient httpClient, Consumer<UpdateInfo> onUpdateAvailable) {
    if (version == null || version.isBlank()) {
      this.currentVersion = "v0.0.0";
    } else if (version.startsWith("v") || version.startsWith("V")) {
      this.currentVersion = "v" + version.substring(1);
    } else {
      this.currentVersion = "v" + version;
    }
    this.httpClient = httpClient;
    this.onUpdateAvailable = onUpdateAvailable;
  }

  private static HttpClient createDefaultHttpClient() {
    try {
      return HttpClient.newHttpClient();
    } catch (Throwable t) {
      FRLogger.warn("Could not create HttpClient for VersionChecker: " + t.getMessage());
      return null;
    }
  }

  /**
   * Gets the normalized current version (always starts with 'v').
   *
   * @return the normalized current version string
   */
  public String getCurrentVersion() {
    return currentVersion;
  }

  @Override
  public void run() {
    if (httpClient == null) {
      return;
    }
    try {
      HttpRequest request =
          HttpRequest.newBuilder()
              .uri(URI.create(GITHUB_RELEASES_URL))
              .header("User-Agent", "Freerouting-Version-Checker")
              .timeout(Duration.ofSeconds(5))
              .build();

      httpClient
          .sendAsync(request, HttpResponse.BodyHandlers.ofString())
          .thenApply(HttpResponse::body)
          .thenAccept(this::processResponse)
          .exceptionally(
              e -> {
                FRLogger.debug("Version check skipped or timed out: " + e.getMessage());
                return null;
              });
    } catch (Exception e) {
      FRLogger.debug("Failed to initiate version check: " + e.getMessage());
    }
  }

  /**
   * Processes the JSON response body from the GitHub releases API.
   *
   * @param responseBody the raw response body string
   */
  void processResponse(String responseBody) {
    if (responseBody == null || responseBody.isBlank()) {
      FRLogger.debug("Received empty response body during version check.");
      return;
    }
    try {
      JsonObject json = JsonParser.parseString(responseBody).getAsJsonObject();
      if (json.has("tag_name")) {
        String latestVersion = json.get("tag_name").getAsString();
        String releaseUrl =
            json.has("html_url") && !json.get("html_url").isJsonNull()
                ? json.get("html_url").getAsString()
                : DEFAULT_RELEASE_PAGE_URL;

        if (isNewerVersion(latestVersion, currentVersion)) {
          FRLogger.info("New version available: " + latestVersion);
          if (onUpdateAvailable != null) {
            String normalizedLatest =
                latestVersion.startsWith("v") || latestVersion.startsWith("V")
                    ? "v" + latestVersion.substring(1)
                    : "v" + latestVersion;
            onUpdateAvailable.accept(new UpdateInfo(currentVersion, normalizedLatest, releaseUrl));
          }
        } else {
          FRLogger.debug(
              "No new version available. Current version is up to date: " + currentVersion);
        }
      } else if (json.has("message")) {
        FRLogger.debug("GitHub release check response: " + json.get("message").getAsString());
      } else {
        FRLogger.debug("GitHub release response does not contain 'tag_name': " + responseBody);
      }
    } catch (Exception e) {
      FRLogger.debug("Failed to parse version check response: " + e.getMessage());
    }
  }

  /**
   * Returns {@code true} if {@code candidateLatest} represents a strictly newer semantic version
   * than {@code current}. Pre-release suffixes (e.g. {@code -SNAPSHOT}, {@code -RC1}) are
   * considered older than the corresponding stable release, and unparsable strings return {@code
   * false}.
   */
  public static boolean isNewerVersion(String candidateLatest, String current) {
    SemVer latestSemVer = SemVer.parseOrNull(candidateLatest);
    SemVer currentSemVer = SemVer.parseOrNull(current);
    if (latestSemVer == null || currentSemVer == null) {
      return false;
    }
    return latestSemVer.compareTo(currentSemVer) > 0;
  }

  private record SemVer(int major, int minor, int patch, boolean preRelease)
      implements Comparable<SemVer> {

    static SemVer parseOrNull(String raw) {
      if (raw == null || raw.isBlank()) {
        return null;
      }
      String s = raw.trim();
      if (s.startsWith("v") || s.startsWith("V")) {
        s = s.substring(1);
      }
      int plusIdx = s.indexOf('+');
      if (plusIdx >= 0) {
        s = s.substring(0, plusIdx);
      }
      int dashIdx = s.indexOf('-');
      boolean isPreRelease = dashIdx >= 0;
      String core = isPreRelease ? s.substring(0, dashIdx) : s;
      String[] parts = core.split("\\.");
      if (parts.length == 0 || parts.length > 3) {
        return null;
      }
      try {
        int major = Integer.parseInt(parts[0]);
        int minor = parts.length > 1 ? Integer.parseInt(parts[1]) : 0;
        int patch = parts.length > 2 ? Integer.parseInt(parts[2]) : 0;
        return new SemVer(major, minor, patch, isPreRelease);
      } catch (NumberFormatException _) {
        return null;
      }
    }

    @Override
    public int compareTo(SemVer other) {
      int cmp = Integer.compare(this.major, other.major);
      if (cmp != 0) {
        return cmp;
      }
      cmp = Integer.compare(this.minor, other.minor);
      if (cmp != 0) {
        return cmp;
      }
      cmp = Integer.compare(this.patch, other.patch);
      if (cmp != 0) {
        return cmp;
      }
      // Stable release (preRelease=false) is newer than a pre-release of the same X.Y.Z
      return Boolean.compare(other.preRelease, this.preRelease);
    }
  }
}
