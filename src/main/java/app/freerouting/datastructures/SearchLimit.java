package app.freerouting.datastructures;

/**
 * A limit that stops a performance critical search. The search asks {@link #limitExceeded()} once
 * per step and stops when it returns true.
 */
public interface SearchLimit {

  /** Returns true, if the search must stop. */
  boolean limitExceeded();
}
