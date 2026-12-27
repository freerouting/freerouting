package app.freerouting.datastructures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class WorkLimitTest {

  @Test
  void isExceededAfterMaxStepsAndStaysExceeded() {
    WorkLimit limit = new WorkLimit(3);

    assertFalse(limit.limitExceeded());
    assertFalse(limit.limitExceeded());
    assertFalse(limit.limitExceeded());
    assertTrue(limit.limitExceeded());
    assertTrue(limit.limitExceeded());
    assertEquals(3, limit.steps());
  }

  @Test
  void zeroStepsIsExceededAtTheFirstStep() {
    WorkLimit limit = new WorkLimit(0);

    assertTrue(limit.limitExceeded());
    assertEquals(0, limit.steps());
  }

  @Test
  void doesNotDependOnElapsedTime() throws InterruptedException {
    WorkLimit limit = new WorkLimit(1);

    Thread.sleep(50);

    assertFalse(limit.limitExceeded());
    assertTrue(limit.limitExceeded());
  }

  @Test
  void rejectsNegativeSteps() {
    assertThrows(IllegalArgumentException.class, () -> new WorkLimit(-1));
  }
}
