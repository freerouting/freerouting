package app.freerouting.core.facade;

import app.freerouting.core.RoutingStage;
import app.freerouting.core.scoring.BoardStatistics;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;

/**
 * Immutable checkpoint snapshot emitted during headless routing when a pass improves the board.
 *
 * @param stage current routing pipeline stage
 * @param passNumber current pass number within the stage
 * @param unroutedConnections number of unrouted connections remaining at this checkpoint
 * @param statistics board statistics at this checkpoint
 * @param sesBytes serialized Specctra SES representation of the board at this checkpoint
 */
public record HeadlessRoutingCheckpoint(
    RoutingStage stage,
    int passNumber,
    int unroutedConnections,
    BoardStatistics statistics,
    byte[] sesBytes) {

  /** Defensively copies {@code sesBytes} to preserve immutability. */
  public HeadlessRoutingCheckpoint {
    sesBytes = sesBytes != null ? sesBytes.clone() : new byte[0];
  }

  @Override
  public byte[] sesBytes() {
    return sesBytes.clone();
  }

  /** Returns the serialized Specctra SES content as a UTF-8 string. */
  public String sesContent() {
    return new String(sesBytes, StandardCharsets.UTF_8);
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (!(o instanceof HeadlessRoutingCheckpoint that)) {
      return false;
    }
    return passNumber == that.passNumber
        && unroutedConnections == that.unroutedConnections
        && stage == that.stage
        && Objects.equals(statistics, that.statistics)
        && Arrays.equals(sesBytes, that.sesBytes);
  }

  @Override
  public int hashCode() {
    int result = Objects.hash(stage, passNumber, unroutedConnections, statistics);
    result = 31 * result + Arrays.hashCode(sesBytes);
    return result;
  }
}
