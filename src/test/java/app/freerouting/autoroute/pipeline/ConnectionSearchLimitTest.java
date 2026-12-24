package app.freerouting.autoroute.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** The search for one connection is limited by steps, doubled with each ripup pass. */
class ConnectionSearchLimitTest {

  private static final long FIRST = AutorouteConnectionRouter.FIRST_PASS_MAX_SEARCH_STEPS;

  @Test
  void doublesWithEachPass() {
    assertEquals(FIRST, AutorouteConnectionRouter.maxSearchSteps(1));
    assertEquals(2 * FIRST, AutorouteConnectionRouter.maxSearchSteps(2));
    assertEquals(4 * FIRST, AutorouteConnectionRouter.maxSearchSteps(3));
    assertEquals(1024 * FIRST, AutorouteConnectionRouter.maxSearchSteps(11));
  }

  @Test
  void capsOnlyThePassWhoseDoublingWouldOverflow() {
    // With 10,000,000 steps in pass 1: pass 40 gets 10,000,000 << 39, pass 41 would overflow.
    int lastExactPass = Long.numberOfLeadingZeros(FIRST);
    long lastExact = Math.multiplyExact(FIRST, 1L << (lastExactPass - 1));

    assertEquals(lastExact, AutorouteConnectionRouter.maxSearchSteps(lastExactPass));
    assertThrows(ArithmeticException.class, () -> Math.multiplyExact(FIRST, 1L << lastExactPass));
    assertEquals(Long.MAX_VALUE, AutorouteConnectionRouter.maxSearchSteps(lastExactPass + 1));
  }

  @Test
  void doesNotOverflowInLatePasses() {
    long previous = 0;
    for (int pass = 1; pass <= 200; pass++) {
      long steps = AutorouteConnectionRouter.maxSearchSteps(pass);
      assertTrue(steps >= previous, "pass " + pass + " must not search less");
      previous = steps;
    }
    assertEquals(Long.MAX_VALUE, AutorouteConnectionRouter.maxSearchSteps(200));
  }
}
