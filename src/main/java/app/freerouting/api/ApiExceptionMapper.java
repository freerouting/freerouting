package app.freerouting.api;

import static app.freerouting.util.gson.GsonProvider.GSON;

import com.google.gson.JsonObject;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.Provider;

/**
 * JAX-RS {@link jakarta.ws.rs.ext.ExceptionMapper} that catches any unhandled {@link Throwable}
 * thrown by a controller or filter and converts it into a response with a JSON body containing an
 * {@code "error"} field and a {@code "documentation"} link.
 *
 * <p>A {@link WebApplicationException} keeps its own status and headers, so Jersey's client errors
 * (405 Method Not Allowed, 406 Not Acceptable, 415 Unsupported Media Type, and the 400 that {@link
 * GsonMessageBodyHandler} raises for a malformed body) reach the client as such. Any other
 * exception is an unexpected failure and becomes an HTTP 500 Internal Server Error.
 *
 * <p>This mapper acts as the last line of defence: structured error cases (e.g. 404, 400) are
 * handled directly inside the controller methods or by {@link NotFoundExceptionMapper}.
 */
@Provider
public class ApiExceptionMapper implements ExceptionMapper<Throwable> {

  @Override
  @Produces(MediaType.APPLICATION_JSON)
  public Response toResponse(Throwable exception) {
    JsonObject errorMessage = new JsonObject();
    errorMessage.addProperty("error", exception.getMessage());
    errorMessage.addProperty(
        "documentation",
        "https://github.com/freerouting/freerouting/blob/master/docs/API/API_v1.md");

    String prettyErrorMessage = GSON.toJson(errorMessage);

    if (exception instanceof WebApplicationException webApplicationException) {
      return Response.fromResponse(webApplicationException.getResponse())
          .entity(prettyErrorMessage)
          .type(MediaType.APPLICATION_JSON)
          .build();
    }

    return Response.status(Response.Status.INTERNAL_SERVER_ERROR)
        .entity(prettyErrorMessage)
        .build();
  }
}
