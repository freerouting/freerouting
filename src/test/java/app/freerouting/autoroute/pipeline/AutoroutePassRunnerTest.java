package app.freerouting.autoroute.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.specctra.DsnReader;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class AutoroutePassRunnerTest {

  private static final String DSN =
      """
      (pcb pass_runner_test (resolution um 1) (unit um)
        (structure (layer top (type signal)) (layer bottom (type signal))
          (boundary (rect pcb 0 0 1000000 1000000)) (rule (width 150) (clearance 150)))
        (placement
          (component ONE_PIN (place U1 1000 1000 front 0))
          (component FOUR_PIN (place U2 5000 1000 front 0))
          (component FAR_PIN (place U3 900000 900000 front 0)))
        (library
          (image ONE_PIN (pin P1 1 0 0))
          (image FOUR_PIN (pin P1 1 0 0) (pin P1 2 1000 0) (pin P1 3 0 1000) (pin P1 4 1000 1000))
          (image FAR_PIN (pin P1 1 0 0))
          (padstack P1 (shape (rect top -100 -100 100 100)) (attach off)))
        (network
          (net N1 (pins U1-1 U2-1))
          (net N2 (pins U3-1))))
      """;

  private static RoutingBoard loadBoard() {
    BoardReadResult result =
        DsnReader.readBoard(
            new ByteArrayInputStream(DSN.getBytes(StandardCharsets.UTF_8)), null, null, "test");
    assertInstanceOf(BoardReadResult.Success.class, result);
    return (RoutingBoard) ((BoardReadResult.Success) result).board();
  }

  @Test
  void invalidateZeroRipupPairsKeepsDistantPairsAndDropsIntersectingPairs() {
    RoutingBoard board = loadBoard();
    int netN1 = board.rules.nets.get("N1", 1).netNumber;
    int netN2 = board.rules.nets.get("N2", 1).netNumber;

    List<Item> allPins = new ArrayList<>(board.getPins());
    Item n1Pin = allPins.stream().filter(p -> p.containsNet(netN1)).findFirst().orElseThrow();
    Item n2Pin = allPins.stream().filter(p -> p.containsNet(netN2)).findFirst().orElseThrow();

    Map<Integer, IntBox> paddedBounds = AutoroutePassRunner.buildPaddedNetBounds(allPins);
    assertTrue(paddedBounds.containsKey(netN1));
    assertTrue(paddedBounds.containsKey(netN2));

    var pairN1 =
        new AutoroutePassRunner.FailedConnectionPair(
            netN1, Set.of(n1Pin.getId()), Set.of(n1Pin.getId() + 100));
    var pairN2 =
        new AutoroutePassRunner.FailedConnectionPair(
            netN2, Set.of(n2Pin.getId()), Set.of(n2Pin.getId() + 100));

    Map<AutoroutePassRunner.FailedConnectionPair, IntBox> zeroRipupPairs = new LinkedHashMap<>();
    zeroRipupPairs.put(pairN1, paddedBounds.get(netN1));
    zeroRipupPairs.put(pairN2, paddedBounds.get(netN2));

    AutoroutePassRunner.invalidateZeroRipupPairs(zeroRipupPairs, List.of(n1Pin));

    assertFalse(zeroRipupPairs.containsKey(pairN1));
    assertTrue(zeroRipupPairs.containsKey(pairN2));
  }

  private static final String THREE_NETS =
      """
      (pcb pass_order_test (resolution um 1) (unit um)
        (structure (layer top (type signal)) (layer bottom (type signal))
          (boundary (rect pcb 0 0 1000000 1000000)) (rule (width 150) (clearance 150)))
        (placement
          (component ONE_PIN (place UA 1000 1000 front 0) (place UB 5000 1000 front 0)
            (place UC 9000 1000 front 0)))
        (library
          (image ONE_PIN (pin P1 1 0 0))
          (padstack P1 (shape (rect top -100 -100 100 100)) (attach off)))
        (network
      %s))
      """;

  /** The pin names, in pass order, after the items of the incomplete net NB moved first. */
  private static List<String> incompleteNetsFirst(String nets) {
    BoardReadResult result =
        DsnReader.readBoard(
            new ByteArrayInputStream(THREE_NETS.formatted(nets).getBytes(StandardCharsets.UTF_8)),
            null,
            null,
            "test");
    RoutingBoard board = (RoutingBoard) ((BoardReadResult.Success) result).board();
    // The pass selected the items in the order UC, UA, UB.
    List<Item> items = new ArrayList<>();
    for (String component : List.of("UC", "UA", "UB")) {
      items.add(
          board.getPins().stream()
              .filter(pin -> pin.componentName().equals(component))
              .findFirst()
              .orElseThrow());
    }
    AutoroutePassRunner.incompleteNetsFirst(items, Set.of(board.rules.nets.get("NB", 1).netNumber));
    return items.stream().map(Item::componentName).toList();
  }

  @Test
  void incompleteNetsFirstKeepsThePassOrderWhateverTheOrderOfTheNetsInTheDesign() {
    List<String> declared =
        incompleteNetsFirst("(net NA (pins UA-1)) (net NB (pins UB-1)) (net NC (pins UC-1))");
    List<String> reversed =
        incompleteNetsFirst("(net NC (pins UC-1)) (net NB (pins UB-1)) (net NA (pins UA-1))");

    assertEquals(List.of("UB", "UC", "UA"), declared);
    assertEquals(declared, reversed);
  }
}
