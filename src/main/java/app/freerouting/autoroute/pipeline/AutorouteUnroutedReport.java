package app.freerouting.autoroute.pipeline;

import app.freerouting.autoroute.FailureReason;
import app.freerouting.autoroute.RoutingFailureLog;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.structure.Component;
import app.freerouting.core.library.Package;
import app.freerouting.drc.AirLine;
import app.freerouting.drc.DesignRulesChecker;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Formats the diagnostic report emitted when autoroute stagnates. */
final class AutorouteUnroutedReport {

  private AutorouteUnroutedReport() {}

  static String build(RoutingBoard board) {
    RoutingFailureLog failureLog = board != null ? board.failureLog : null;
    Map<String, FailureReason> netFailureReasons =
        failureLog != null ? failureLog.getNetFailureReasons() : Map.of();
    return build(board, failureLog, netFailureReasons);
  }

  static String build(RoutingBoard board, Map<String, FailureReason> netFailureReasons) {
    return build(board, null, netFailureReasons != null ? netFailureReasons : Map.of());
  }

  private static String build(
      RoutingBoard board,
      RoutingFailureLog failureLog,
      Map<String, FailureReason> netFailureReasons) {
    DesignRulesChecker tempDrc = new DesignRulesChecker(board, null);
    tempDrc.calculateAllIncompletes();
    AirLine[] airlines = tempDrc.getAllAirlines();

    if (airlines == null || airlines.length == 0) {
      return "  (no unrouted connections found)";
    }

    Map<String, List<AirLine>> byNet = new LinkedHashMap<>();
    for (AirLine airline : airlines) {
      String netName = airline.net != null ? airline.net.name : "(unknown net)";
      byNet.computeIfAbsent(netName, k -> new ArrayList<>()).add(airline);
    }

    StringBuilder result = new StringBuilder();
    for (Map.Entry<String, List<AirLine>> entry : byNet.entrySet()) {
      String netName = entry.getKey();
      List<AirLine> netAirlines = entry.getValue();
      int count = netAirlines.size();
      FailureReason netReason = netFailureReasons.get(netName);

      boolean hasItemLevelReason = false;
      if (failureLog != null) {
        for (AirLine airline : netAirlines) {
          if (failureLog.resolveItemFailureReason(airline.fromItem, airline.toItem, netName)
              != null) {
            hasItemLevelReason = true;
            break;
          }
        }
      }

      result
          .append("  Net '")
          .append(netName)
          .append("' (")
          .append(count)
          .append(" unrouted connection")
          .append(count == 1 ? "" : "s")
          .append("):\n");
      for (AirLine airline : netAirlines) {
        String fromDesc = describeItem(board, airline.fromItem);
        String toDesc = describeItem(board, airline.toItem);
        result.append("    - ").append(fromDesc).append("  ->  ").append(toDesc);
        if (hasItemLevelReason) {
          FailureReason itemReason =
              failureLog.resolveItemFailureReason(airline.fromItem, airline.toItem, netName);
          FailureReason effectiveReason = itemReason != null ? itemReason : netReason;
          appendInlineReason(result, effectiveReason);
        }
        result.append('\n');
      }
      if (netReason != null) {
        result
            .append("    Last failure reason (")
            .append(netReason.type())
            .append("): ")
            .append(netReason.description())
            .append('\n');
      }
      if (failureLog != null) {
        Map<FailureReason.FailureType, Integer> histogram = failureLog.getNetFailureCounts(netName);
        if (!histogram.isEmpty()) {
          result.append("    Failure histogram: ");
          appendHistogram(result, histogram);
          result.append('\n');
        }
      }
    }
    return result.toString().stripTrailing();
  }

  private static void appendInlineReason(StringBuilder result, FailureReason reason) {
    if (reason == null) {
      return;
    }
    result.append(" [").append(reason.type());
    if (!reason.description().isEmpty()) {
      result.append(": ").append(reason.description());
    }
    result.append(']');
  }

  private static void appendHistogram(
      StringBuilder result, Map<FailureReason.FailureType, Integer> counts) {
    boolean first = true;
    for (Map.Entry<FailureReason.FailureType, Integer> entry : counts.entrySet()) {
      if (!first) {
        result.append(", ");
      }
      result.append(entry.getKey().name()).append('=').append(entry.getValue());
      first = false;
    }
  }

  /**
   * Returns a short, user-friendly description of a board item suitable for the stagnation report.
   * For pins the format is {@code ComponentName-PinName}; all other item types use a generic form.
   */
  private static String describeItem(RoutingBoard board, Item item) {
    if (item instanceof Pin pin) {
      try {
        Component component = board.components.get(pin.getComponentId());
        if (component != null) {
          Package componentPackage = component.getPackage();
          if (componentPackage != null) {
            Package.Pin packagePin = componentPackage.getPin(pin.pinIndex);
            if (packagePin != null) {
              return component.name + "-" + packagePin.name;
            }
          }
          return component.name + " (pin #" + pin.pinIndex + ")";
        }
      } catch (Exception e) {
        // Fall through to the generic representation.
      }
    }
    return item != null ? item.toString() : "(unknown)";
  }
}
