package app.freerouting.core;

import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;

/**
 * Identifies the running Freerouting build and the KiCad plugin that started the job. The values
 * are logged at the start of every job so a mismatched plugin and JAR are visible.
 */
public final class JobBuildIdentity {

  private JobBuildIdentity() {}

  /** Returns the git commit of the running JAR or class directory, or {@code unknown}. */
  public static String jarCommit() {
    String fromManifest = manifestRevision();
    if (fromManifest != null && !fromManifest.isBlank()) {
      return fromManifest.trim();
    }
    String fromGit = gitHead(classLocation());
    return fromGit == null || fromGit.isBlank() ? "unknown" : fromGit;
  }

  /** Returns the filesystem path of the running JAR or class directory. */
  public static String jarPath() {
    Path location = classLocation();
    return location == null ? "unknown" : location.toAbsolutePath().normalize().toString();
  }

  /**
   * Returns the plugin commit stored on the job, then the environment, otherwise {@code unknown}.
   */
  public static String pluginCommit(RoutingJob job) {
    if (job != null && job.pluginCommit != null && !job.pluginCommit.isBlank()) {
      return job.pluginCommit.trim();
    }
    String env = System.getenv("FREEROUTING_PLUGIN_COMMIT");
    return env == null || env.isBlank() ? "unknown" : env.trim();
  }

  /** Logs plugin commit, JAR commit and JAR path. Warns when the two commits differ. */
  public static void logJobStart(RoutingJob job) {
    if (job == null) {
      return;
    }
    String plugin = pluginCommit(job);
    String jar = jarCommit();
    String path = jarPath();
    job.logInfo(
        "Job start: plugin commit " + plugin + ", JAR commit " + jar + ", JAR path " + path);
    if (!"unknown".equals(plugin) && !"unknown".equals(jar) && !plugin.equals(jar)) {
      job.logWarning(
          "Plugin commit "
              + plugin
              + " differs from JAR commit "
              + jar
              + ". Use the plugin and the JAR from the same Freerouting checkout.");
    }
  }

  private static String manifestRevision() {
    Path location = classLocation();
    if (location == null || !Files.isRegularFile(location)) {
      return null;
    }
    try (JarFile jar = new JarFile(location.toFile())) {
      Manifest manifest = jar.getManifest();
      if (manifest == null) {
        return null;
      }
      Attributes attributes = manifest.getMainAttributes();
      String revision = attributes.getValue("Build-Revision");
      return revision == null ? null : revision.trim();
    } catch (IOException e) {
      return null;
    }
  }

  private static Path classLocation() {
    try {
      CodeSource source = JobBuildIdentity.class.getProtectionDomain().getCodeSource();
      if (source == null) {
        return null;
      }
      URL url = source.getLocation();
      if (url == null) {
        return null;
      }
      URI uri = url.toURI();
      return Path.of(uri);
    } catch (Exception e) {
      return null;
    }
  }

  private static String gitHead(Path start) {
    if (start == null) {
      return null;
    }
    Path current = Files.isRegularFile(start) ? start.getParent() : start;
    for (int i = 0; i < 8 && current != null; i++) {
      Path git = current.resolve(".git");
      if (Files.exists(git)) {
        String head = readGitHead(git, current);
        if (head != null && !head.isBlank()) {
          return head;
        }
      }
      current = current.getParent();
    }
    return null;
  }

  private static String readGitHead(Path git, Path workTree) {
    try {
      Path gitDir = git;
      if (Files.isRegularFile(git)) {
        String pointer = Files.readString(git).trim();
        if (!pointer.startsWith("gitdir:")) {
          return null;
        }
        gitDir = workTree.resolve(pointer.substring("gitdir:".length()).trim()).normalize();
      }
      Path headFile = gitDir.resolve("HEAD");
      if (!Files.isRegularFile(headFile)) {
        return null;
      }
      String head = Files.readString(headFile).trim();
      if (!head.startsWith("ref:")) {
        return head.isBlank() ? null : head;
      }
      String refName = head.substring("ref:".length()).trim();
      Path refFile = gitDir.resolve(refName);
      if (Files.isRegularFile(refFile)) {
        String commit = Files.readString(refFile).trim();
        return commit.isBlank() ? null : commit;
      }
      Path commonDir = gitDir;
      Path commonPointer = gitDir.resolve("commondir");
      if (Files.isRegularFile(commonPointer)) {
        commonDir = gitDir.resolve(Files.readString(commonPointer).trim()).normalize();
        Path commonRef = commonDir.resolve(refName);
        if (Files.isRegularFile(commonRef)) {
          String commit = Files.readString(commonRef).trim();
          return commit.isBlank() ? null : commit;
        }
      }
      Path packed = commonDir.resolve("packed-refs");
      if (Files.isRegularFile(packed)) {
        for (String line : Files.readAllLines(packed)) {
          if (line.isBlank() || line.startsWith("#") || line.startsWith("^")) {
            continue;
          }
          String[] parts = line.trim().split("\\s+");
          if (parts.length >= 2 && refName.equals(parts[1])) {
            return parts[0];
          }
        }
      }
      return null;
    } catch (IOException e) {
      return null;
    }
  }
}
