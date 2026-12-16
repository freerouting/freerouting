package app.freerouting.api.v1;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/**
 * Alias of {@link AnalyticsControllerV1} exposed at {@code /v1/telemetry}. Both paths accept the
 * same payloads and write to the same BigQuery backend.
 */
@Path("/v1/telemetry")
@Tag(name = "Telemetry", description = "Endpoints for recording telemetry events")
public class TelemetryControllerV1 {

  private final AnalyticsControllerV1 delegate = new AnalyticsControllerV1();

  /**
   * Records a telemetry event.
   *
   * @param requestBody JSON request payload
   * @return HTTP response
   */
  @Operation(
      summary = "Record telemetry event",
      description = "Alias of POST /v1/analytics/track. Records a telemetry event.")
  @POST
  @Path("/track")
  @Consumes(MediaType.APPLICATION_JSON)
  public Response trackAction(String requestBody) {
    return delegate.trackAction(requestBody);
  }

  /**
   * Records user traits when extended telemetry is enabled.
   *
   * @param requestBody JSON request payload
   * @return HTTP response
   */
  @Operation(
      summary = "Identify telemetry profile",
      description = "Alias of POST /v1/analytics/identify. Associates profile traits.")
  @POST
  @Path("/identify")
  @Consumes(MediaType.APPLICATION_JSON)
  public Response identity(String requestBody) {
    return delegate.identity(requestBody);
  }
}
