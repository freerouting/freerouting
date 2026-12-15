package app.freerouting.core.facade;

/**
 * Callback interface notified when headless routing completes a pass that improves unrouted
 * connections.
 */
@FunctionalInterface
public interface HeadlessCheckpointListener {

  /**
   * Called synchronously on the routing thread when a pass improves unrouted connections.
   *
   * @param checkpoint immutable snapshot containing board metrics and serialized output
   */
  void onCheckpoint(HeadlessRoutingCheckpoint checkpoint);

  /** Returns {@code true} if Specctra SES bytes should be serialized for checkpoints. */
  default boolean wantsSes() {
    return true;
  }

  /** Returns {@code true} if KiCad JSON bytes should be serialized for checkpoints. */
  default boolean wantsKiCadJson() {
    return false;
  }
}
