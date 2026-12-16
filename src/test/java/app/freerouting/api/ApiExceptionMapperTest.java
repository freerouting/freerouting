package app.freerouting.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.api.dto.AutorouteRequest;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.NotAllowedException;
import jakarta.ws.rs.NotSupportedException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.io.ByteArrayInputStream;
import java.lang.annotation.Annotation;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class ApiExceptionMapperTest {

  private final ApiExceptionMapper mapper = new ApiExceptionMapper();

  @Test
  void clientErrorKeepsItsStatusAndHeaders() {
    Response response = mapper.toResponse(new NotAllowedException("GET", new String[] {"HEAD"}));

    assertEquals(405, response.getStatus());
    assertTrue(
        response.getAllowedMethods().contains("GET"), response.getAllowedMethods()::toString);
    assertEquals(MediaType.APPLICATION_JSON_TYPE, response.getMediaType());
    assertTrue(response.getEntity().toString().contains("\"error\""));
  }

  @Test
  void unsupportedMediaTypeIs415() {
    assertEquals(415, mapper.toResponse(new NotSupportedException()).getStatus());
  }

  @Test
  void unexpectedExceptionIs500() {
    Response response = mapper.toResponse(new IllegalStateException("boom"));

    assertEquals(500, response.getStatus());
    assertTrue(response.getEntity().toString().contains("boom"));
  }

  @Test
  void malformedJsonBodyIsBadRequest() {
    for (String body : new String[] {"{", "[]", "{\"timeout_seconds\": \"abc\"}"}) {
      BadRequestException exception =
          assertThrows(BadRequestException.class, () -> read(body), body);

      assertEquals(400, mapper.toResponse(exception).getStatus(), body);
    }
  }

  @SuppressWarnings("unchecked")
  private static Object read(String body) throws Exception {
    return new GsonMessageBodyHandler()
        .readFrom(
            (Class<Object>) (Class<?>) AutorouteRequest.class,
            AutorouteRequest.class,
            new Annotation[0],
            MediaType.APPLICATION_JSON_TYPE,
            null,
            new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));
  }
}
