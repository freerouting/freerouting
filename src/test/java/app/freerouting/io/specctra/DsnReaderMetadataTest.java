package app.freerouting.io.specctra;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.Freerouting;
import app.freerouting.io.BoardMetadata;
import app.freerouting.io.BoardReadResult;
import app.freerouting.settings.GlobalSettings;
import java.io.InputStream;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DsnReaderMetadataTest {

  @BeforeEach
  void setUp() {
    Freerouting.globalSettings = new GlobalSettings();
  }

  @Test
  void readMetadataExtractsLayerCount() {
    InputStream in = DsnTestFixtures.openResource("Issue143-rpi_splitter.dsn");
    BoardReadResult result = DsnReader.readMetadata(in);

    assertInstanceOf(BoardReadResult.Success.class, result);
    assertEquals(2, ((BoardReadResult.Success) result).metadata().layerCount());
  }

  @Test
  void readMetadataExtractsHostCad() {
    InputStream in = DsnTestFixtures.openResource("Issue508-DAC2020_bm01.dsn");
    BoardReadResult result = DsnReader.readMetadata(in);

    assertInstanceOf(BoardReadResult.Success.class, result);
    BoardMetadata meta = ((BoardReadResult.Success) result).metadata();
    assertNotNull(meta.hostCad(), "hostCad must not be null"); // exact value depends on the fixture
  }

  @Test
  void readMetadataCompletesWithinReasonableTimeOnLargeDsn() {
    assertTimeoutPreemptively(
        Duration.ofSeconds(5),
        () -> DsnReader.readMetadata(DsnTestFixtures.openResource("Issue187-processor.Z80.dsn")));
  }

  @Test
  void readMetadataReturnsParseErrorForNullStream() {
    BoardReadResult result = DsnReader.readMetadata(null);
    assertInstanceOf(BoardReadResult.ParseError.class, result);
  }

  @Test
  void readMetadataPopulatesUnit() {
    InputStream in = DsnTestFixtures.openResource("Issue143-rpi_splitter.dsn");
    BoardReadResult result = DsnReader.readMetadata(in);

    assertInstanceOf(BoardReadResult.Success.class, result);
    BoardMetadata meta = ((BoardReadResult.Success) result).metadata();
    assertNotNull(meta.unit(), "unit must be set from (resolution ...) scope");
  }

  /**
   * The metadata read stops building the board after the layers and rules: keepouts and planes,
   * whose split into convex tiles dominates the load of large pours, are left out.
   */
  @Test
  void readMetadataLeavesOutThePlanes() {
    InputStream in = DsnTestFixtures.openResource("Plane-fill-like-kicad-2layer.dsn");
    BoardReadResult result = DsnReader.readMetadata(in);

    assertInstanceOf(BoardReadResult.Success.class, result);
    BoardReadResult.Success success = (BoardReadResult.Success) result;
    assertEquals(2, success.metadata().layerCount());
    assertNotNull(success.board(), "the board is created from the structure scope");
    assertTrue(
        success.board().getConductionAreas().isEmpty(),
        "no plane is inserted by the metadata read");
  }
}
