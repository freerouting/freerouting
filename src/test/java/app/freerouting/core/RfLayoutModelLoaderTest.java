package app.freerouting.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import app.freerouting.rules.RfLayoutKind;
import app.freerouting.rules.RfLayoutModel;
import java.net.URISyntaxException;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class RfLayoutModelLoaderTest {

  @Test
  void loadsMadeUpPlacementBoostersAndDenormalizesInsideTheOutlineBox() throws URISyntaxException {
    Path directory = Path.of(getClass().getClassLoader().getResource("layout-model").toURI());
    RfLayoutModel model = RfLayoutModelLoader.load(directory);
    double[] features = RfLayoutModel.features("capacitor", true, false, 0, 2, 40.0, 20.0, "UHF");
    RfLayoutModel.Pose pose = model.predict(features, 10.0, 20.0, 50.0, 40.0);
    assertEquals(20.0, pose.xmm(), 1.0e-9);
    assertEquals(30.0, pose.ymm(), 1.0e-9);
    assertEquals(0.0, pose.rotationDegrees(), 1.0e-9);
  }

  @Test
  void kindOfUsesTheReferencePrefix() {
    assertEquals("capacitor", RfLayoutKind.of("C35", "C_0603", "100n"));
    assertEquals("ferrite", RfLayoutKind.of("FB4", "L_0805", "ferrite"));
    assertEquals(true, RfLayoutKind.isRfCan("SH1", "Shield", "can"));
    assertEquals(false, RfLayoutKind.isRfCan("C1", "C_0603", "100n"));
  }

  @Test
  void missingDirectoryIsAnError() {
    assertThrows(
        IllegalArgumentException.class, () -> RfLayoutModelLoader.load(Path.of("/no/such/layout")));
  }
}
