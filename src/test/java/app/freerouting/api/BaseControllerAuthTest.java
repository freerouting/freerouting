package app.freerouting.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.MultivaluedMap;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;

class BaseControllerAuthTest {

  @Test
  void missingHeadersAreRejected() {
    ControllerUnderTest controller = new ControllerUnderTest();
    controller.setHttpHeaders(headers(Map.of()));
    assertThrows(IllegalArgumentException.class, controller::authenticate);
  }

  @Test
  void invalidUuidIsRejected() {
    ControllerUnderTest controller = new ControllerUnderTest();
    controller.setHttpHeaders(headers(Map.of("Freerouting-Profile-ID", "not-a-uuid")));
    assertThrows(IllegalArgumentException.class, controller::authenticate);
  }

  @Test
  void emailHeaderAloneIsRejectedUntilLookupExists() {
    ControllerUnderTest controller = new ControllerUnderTest();
    controller.setHttpHeaders(headers(Map.of("Freerouting-Profile-Email", "user@example.com")));
    IllegalArgumentException thrown =
        assertThrows(IllegalArgumentException.class, controller::authenticate);
    assertTrueMessageContains(thrown, "not implemented");
  }

  @Test
  void validUuidIsAcceptedWithoutAuthEndpoint() {
    UUID id = UUID.fromString("00000000-0000-0000-0000-000000000001");
    ControllerUnderTest controller = new ControllerUnderTest();
    controller.setHttpHeaders(headers(Map.of("Freerouting-Profile-ID", id.toString())));
    assertEquals(id, controller.authenticate());
  }

  private static void assertTrueMessageContains(IllegalArgumentException thrown, String needle) {
    if (thrown.getMessage() == null || !thrown.getMessage().contains(needle)) {
      throw new AssertionError("expected message to contain '" + needle + "': " + thrown.getMessage());
    }
  }

  private static HttpHeaders headers(Map<String, String> values) {
    return new MapHeaders(values);
  }

  private static final class ControllerUnderTest extends BaseController {
    UUID authenticate() {
      return authenticateUser();
    }
  }

  private static final class MapHeaders implements HttpHeaders {
    private final Map<String, String> values;

    MapHeaders(Map<String, String> values) {
      this.values = values;
    }

    @Override
    public List<String> getRequestHeader(String name) {
      String value = values.get(name);
      return value == null ? null : List.of(value);
    }

    @Override
    public String getHeaderString(String name) {
      return values.get(name);
    }

    @Override
    public boolean containsHeaderString(
        String name, String value, Predicate<String> valueOffPredicate) {
      String header = values.get(name);
      return header != null && valueOffPredicate.test(header);
    }

    @Override
    public MultivaluedMap<String, String> getRequestHeaders() {
      MultivaluedHashMap<String, String> map = new MultivaluedHashMap<>();
      values.forEach(map::add);
      return map;
    }

    @Override
    public List<jakarta.ws.rs.core.MediaType> getAcceptableMediaTypes() {
      return List.of();
    }

    @Override
    public List<Locale> getAcceptableLanguages() {
      return List.of();
    }

    @Override
    public jakarta.ws.rs.core.MediaType getMediaType() {
      return null;
    }

    @Override
    public Locale getLanguage() {
      return null;
    }

    @Override
    public Map<String, jakarta.ws.rs.core.Cookie> getCookies() {
      return Map.of();
    }

    @Override
    public Date getDate() {
      return null;
    }

    @Override
    public int getLength() {
      return -1;
    }
  }
}
