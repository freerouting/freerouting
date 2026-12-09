package app.freerouting.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.core.HttpHeaders;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class BaseControllerTest {

  private static final String PROFILE_ID = "Freerouting-Profile-ID";
  private static final String PROFILE_EMAIL = "Freerouting-Profile-Email";

  private static final class Controller extends BaseController {
    UUID authenticate() {
      return authenticateUser();
    }
  }

  private static Controller controllerWith(String profileId, String profileEmail) {
    HttpHeaders headers = mock(HttpHeaders.class);
    when(headers.getHeaderString(PROFILE_ID)).thenReturn(profileId);
    when(headers.getHeaderString(PROFILE_EMAIL)).thenReturn(profileEmail);
    Controller controller = new Controller();
    controller.setHttpHeaders(headers);
    return controller;
  }

  private static int statusOf(Controller controller) {
    BadRequestException exception =
        assertThrows(BadRequestException.class, controller::authenticate);
    return new ApiExceptionMapper().toResponse(exception).getStatus();
  }

  @Test
  void missingProfileHeadersAreBadRequest() {
    assertEquals(400, statusOf(controllerWith(null, null)));
    assertEquals(400, statusOf(controllerWith("", "")));
  }

  @Test
  void unparsableProfileIdIsBadRequest() {
    assertEquals(400, statusOf(controllerWith("not-a-uuid", null)));
  }

  @Test
  void validProfileIdIsReturned() {
    UUID id = UUID.randomUUID();
    assertEquals(id, controllerWith(id.toString(), null).authenticate());
  }
}
