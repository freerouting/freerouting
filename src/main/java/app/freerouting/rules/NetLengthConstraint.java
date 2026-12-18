package app.freerouting.rules;

import app.freerouting.board.state.Communication;
import java.io.Serializable;
import java.util.function.DoubleUnaryOperator;

/**
 * Immutable representation of trace length constraints for a net or net class.
 *
 * <p>Length values are expressed in internal board coordinate units. A value of {@code <= 0}
 * indicates that the respective bound is unconstrained.
 *
 * @param minLength the minimum allowed trace length, or {@code <= 0} if unconstrained
 * @param maxLength the maximum allowed trace length, or {@code <= 0} if unconstrained
 */
public record NetLengthConstraint(double minLength, double maxLength) implements Serializable {

  private static final long serialVersionUID = 1L;

  /** Unconstrained length instance with no minimum and no maximum limit. */
  public static final NetLengthConstraint UNCONSTRAINED = new NetLengthConstraint(0.0, 0.0);

  /**
   * Creates a {@link NetLengthConstraint} from canonical physical nanometer bounds.
   *
   * @param minLengthNm minimum length in nanometers ({@code <= 0} if unconstrained)
   * @param maxLengthNm maximum length in nanometers ({@code <= 0} if unconstrained)
   * @param communication board coordinate communication context
   * @return length constraint in board units
   */
  public static NetLengthConstraint fromNanometers(
      long minLengthNm, long maxLengthNm, Communication communication) {
    double minBoard = PhysicalLengthUnits.nmToBoard(minLengthNm, communication);
    double maxBoard = PhysicalLengthUnits.nmToBoard(maxLengthNm, communication);
    if (maxBoard > 0.0 && maxBoard < minBoard) {
      maxBoard = 0.0;
    }
    return new NetLengthConstraint(minBoard, maxBoard);
  }

  /**
   * Creates a {@link NetLengthConstraint} from Specctra DSN values, normalizing Specctra's rule
   * that a positive {@code maxLength < minLength} ignores {@code maxLength}.
   */
  public static NetLengthConstraint fromDsn(
      double maxLengthDsn, double minLengthDsn, DoubleUnaryOperator dsnToBoard) {
    double maxBoard =
        (maxLengthDsn > 0.0)
            ? (dsnToBoard != null ? dsnToBoard.applyAsDouble(maxLengthDsn) : maxLengthDsn)
            : 0.0;
    double minBoard =
        (minLengthDsn > 0.0)
            ? (dsnToBoard != null ? dsnToBoard.applyAsDouble(minLengthDsn) : minLengthDsn)
            : 0.0;
    if (maxBoard > 0.0 && maxBoard < minBoard) {
      maxBoard = 0.0;
    }
    return (maxBoard > 0.0 || minBoard > 0.0)
        ? new NetLengthConstraint(minBoard, maxBoard)
        : UNCONSTRAINED;
  }

  /** Returns the minimum length in nanometers, or {@code 0} if unconstrained. */
  public long minLengthNm(Communication communication) {
    return hasMin() ? PhysicalLengthUnits.boardToNm(this.minLength, communication) : 0L;
  }

  /** Returns the maximum length in nanometers, or {@code 0} if unconstrained. */
  public long maxLengthNm(Communication communication) {
    return hasMax() ? PhysicalLengthUnits.boardToNm(this.maxLength, communication) : 0L;
  }

  /** Returns the target length in nanometers, or {@code 0} if unconstrained. */
  public long targetLengthNm(Communication communication) {
    double target = targetLength();
    return target > 0.0 ? PhysicalLengthUnits.boardToNm(target, communication) : 0L;
  }

  /**
   * Returns true if a minimum trace length constraint is defined.
   *
   * @return true if {@code minLength > 0}
   */
  public boolean hasMin() {
    return this.minLength > 0.0;
  }

  /**
   * Returns true if a maximum trace length constraint is defined.
   *
   * @return true if {@code maxLength > 0}
   */
  public boolean hasMax() {
    return this.maxLength > 0.0;
  }

  /**
   * Returns true if at least one length constraint (minimum or maximum) is defined.
   *
   * @return true if either minimum or maximum length is restricted
   */
  public boolean isConstrained() {
    return hasMin() || hasMax();
  }

  /**
   * Calculates the target length for length tuning algorithms.
   *
   * <p>If both minimum and maximum are defined, returns the midpoint between them. If only minimum
   * is defined, returns the minimum. If only maximum is defined, returns the maximum. If
   * unconstrained, returns 0.0.
   *
   * @return the target length in board coordinate units
   */
  public double targetLength() {
    if (hasMin() && hasMax()) {
      return (this.minLength + this.maxLength) / 2.0;
    }
    if (hasMin()) {
      return this.minLength;
    }
    if (hasMax()) {
      return this.maxLength;
    }
    return 0.0;
  }

  /**
   * Checks whether the given routed trace length satisfies this constraint.
   *
   * @param currentLength the cumulative trace length to check
   * @return true if the length satisfies both minimum and maximum constraints
   */
  public boolean isSatisfied(double currentLength) {
    if (hasMin() && currentLength < this.minLength) {
      return false;
    }
    if (hasMax() && currentLength > this.maxLength) {
      return false;
    }
    return true;
  }
}
