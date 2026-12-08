package app.freerouting.api.v1;

import static org.junit.jupiter.api.Assertions.assertEquals;

import app.freerouting.Freerouting;
import app.freerouting.settings.GlobalSettings;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AnalyticsControllerV1Test {

  private GlobalSettings previousGlobalSettings;
  private AnalyticsControllerV1 controller;

  @BeforeEach
  void setUp() {
    previousGlobalSettings = Freerouting.globalSettings;
    Freerouting.globalSettings = new GlobalSettings();
    Freerouting.globalSettings.usageAndDiagnosticData.bigqueryServiceAccountKey = null;
    controller = new AnalyticsControllerV1();
  }

  @AfterEach
  void tearDown() {
    Freerouting.globalSettings = previousGlobalSettings;
  }

  @Test
  void trackActionRejectsMalformedJson() {
    Response response = controller.trackAction("{not-json");
    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
  }

  @Test
  void trackActionRejectsMissingOrBlankEventName() {
    Response missing = controller.trackAction("{\"properties\":{\"page_path\":\"/donate.html\"}}");
    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), missing.getStatus());

    Response blank = controller.trackAction("{\"event\":\"   \"}");
    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), blank.getStatus());
  }

  @Test
  void trackActionRejectsUnsafeEventName() {
    Response response = controller.trackAction("{\"event\":\"../drop;table\"}");
    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
  }

  @Test
  void trackActionAcceptsValidWebsiteEventPayload() {
    String payload =
        """
        {
          "event": "Website Event",
          "properties": {
            "event_action": "page_viewed",
            "page_path": "/donate.html",
            "utm_source": "app",
            "utm_medium": "routing_summary"
          }
        }
        """;
    Response response = controller.trackAction(payload);
    // Passes input validation and reaches the BigQuery key check.
    assertEquals(Response.Status.INTERNAL_SERVER_ERROR.getStatusCode(), response.getStatus());
  }

  @Test
  void trackActionAcceptsValidWebsiteEventPayloadWithSurroundingWhitespace() {
    String payload =
        """
        {
          "event": "  Website Event  ",
          "properties": {
            "event_action": "page_viewed",
            "page_path": "/donate.html",
            "utm_source": "app",
            "utm_medium": "routing_summary"
          }
        }
        """;
    Response response = controller.trackAction(payload);
    // Trims whitespace, passes input validation, and reaches the BigQuery key check.
    assertEquals(Response.Status.INTERNAL_SERVER_ERROR.getStatusCode(), response.getStatus());
  }

  @Test
  void identifyRejectsMalformedJson() {
    Response response = controller.identity("{bad-json");
    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
  }
}
