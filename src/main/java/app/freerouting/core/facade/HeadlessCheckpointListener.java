package app.freerouting.core.facade;

/**
 * Functional callback interface for receiving serialized board checkpoints on pass improvements
 * during headless routing.
 */
@FunctionalInterface
public interface HeadlessCheckpointListener {

  /**
   * Invoked when routing improves the board and a new checkpoint has been serialized.
   *
   * @param checkpoint the serialized checkpoint snapshot
   */
  void onCheckpoint(HeadlessRoutingCheckpoint checkpoint);
}
