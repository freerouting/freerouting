package app.freerouting.core;

import app.freerouting.rules.RfGraphPlacementModel;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/** Loads the v26_2/B graph placement network from a file or directory outside the repository. */
public final class RfGraphPlacementModelLoader {

  private RfGraphPlacementModelLoader() {}

  /** Loads one {@code .json} file, or every {@code gnn_place*.json} file of a directory. */
  public static RfGraphPlacementModel load(Path path) {
    List<Path> files = new ArrayList<>();
    try {
      if (Files.isDirectory(path)) {
        try (Stream<Path> listing = Files.list(path)) {
          listing
              .filter(
                  p -> {
                    String name = p.getFileName().toString();
                    return name.startsWith("gnn_place") && name.endsWith(".json");
                  })
              .sorted()
              .forEach(files::add);
        }
        if (files.isEmpty()) {
          throw new IllegalArgumentException("no gnn_place*.json file in " + path);
        }
      } else if (Files.isRegularFile(path)) {
        files.add(path);
      } else {
        throw new IllegalArgumentException("not found: " + path);
      }
      List<RfGraphPlacementModel.Weights> members = new ArrayList<>();
      for (Path file : files) {
        members.add(read(file));
      }
      return new RfGraphPlacementModel(members);
    } catch (IOException e) {
      throw new IllegalArgumentException("could not read " + path + ": " + e.getMessage(), e);
    }
  }

  private static RfGraphPlacementModel.Weights read(Path file) throws IOException {
    String text = Files.readString(file, StandardCharsets.UTF_8);
    try {
      JsonObject root = JsonParser.parseString(text).getAsJsonObject();
      Gson gson = new Gson();
      if (!root.has("w_in") || !root.has("steps") || !root.has("rot_classes")) {
        throw new IllegalArgumentException("w_in, steps or rot_classes is missing");
      }
      return new RfGraphPlacementModel.Weights(
          root.get("steps").getAsInt(),
          gson.fromJson(root.get("w_in"), double[][].class),
          gson.fromJson(root.get("w_msg"), double[][].class),
          gson.fromJson(root.get("w_self"), double[][].class),
          gson.fromJson(root.get("w_xy"), double[][].class),
          gson.fromJson(root.get("b_xy"), double[].class),
          gson.fromJson(root.get("w_rot"), double[][].class),
          gson.fromJson(root.get("b_rot"), double[].class),
          gson.fromJson(root.get("rot_classes"), double[].class));
    } catch (RuntimeException e) {
      throw new IllegalArgumentException(
          file + " is not a graph placement network: " + e.getMessage(), e);
    }
  }
}
