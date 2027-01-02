package app.freerouting.core;

import app.freerouting.rules.RfLayoutModel;
import app.freerouting.rules.RfLightGbmBooster;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Loads the trained layout placement model from a directory outside the repository. */
public final class RfLayoutModelLoader {

  private RfLayoutModelLoader() {}

  /** Loads the four placement boosters from {@code directory}. */
  public static RfLayoutModel load(Path directory) {
    if (directory == null) {
      throw new IllegalArgumentException("Layout model path is missing");
    }
    if (!Files.isDirectory(directory)) {
      throw new IllegalArgumentException("Layout model directory was not found: " + directory);
    }
    return new RfLayoutModel(
        loadBooster(directory, "lgbm_place_x_norm.txt"),
        loadBooster(directory, "lgbm_place_y_norm.txt"),
        loadBooster(directory, "lgbm_place_rot_sin.txt"),
        loadBooster(directory, "lgbm_place_rot_cos.txt"));
  }

  private static RfLightGbmBooster loadBooster(Path directory, String fileName) {
    Path path = directory.resolve(fileName);
    if (!Files.isRegularFile(path)) {
      throw new IllegalArgumentException("Layout model file was not found: " + path);
    }
    try {
      return RfLightGbmBooster.parse(
          Files.readString(path, StandardCharsets.UTF_8), path.toString());
    } catch (IOException e) {
      throw new IllegalArgumentException("Layout model file could not be read: " + path, e);
    }
  }
}
