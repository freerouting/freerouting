package app.freerouting.cli.daemon.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class PipeNameValidatorTest {

  @Test
  void acceptsValidBareAndPrefixedPipeNames() {
    assertEquals(
        "\\\\.\\pipe\\freerouting-cli", PipeNameValidator.validateAndNormalize("freerouting-cli"));
    assertEquals(
        "\\\\.\\pipe\\my_pipe.1", PipeNameValidator.validateAndNormalize("\\\\.\\pipe\\my_pipe.1"));
  }

  @Test
  void rejectsTraversalAndInvalidCharacters() {
    assertThrows(
        IllegalArgumentException.class, () -> PipeNameValidator.validateAndNormalize(null));
    assertThrows(
        IllegalArgumentException.class, () -> PipeNameValidator.validateAndNormalize("   "));
    assertThrows(
        IllegalArgumentException.class, () -> PipeNameValidator.validateAndNormalize("../evil"));
    assertThrows(
        IllegalArgumentException.class, () -> PipeNameValidator.validateAndNormalize("a\\b"));
    assertThrows(
        IllegalArgumentException.class, () -> PipeNameValidator.validateAndNormalize("a/b"));
    assertThrows(
        IllegalArgumentException.class,
        () -> PipeNameValidator.validateAndNormalize("bad pipe name"));
    assertThrows(
        IllegalArgumentException.class,
        () -> PipeNameValidator.validateAndNormalize("a".repeat(129)));
  }
}
