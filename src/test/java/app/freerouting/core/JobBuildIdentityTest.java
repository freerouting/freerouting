package app.freerouting.core;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import org.junit.jupiter.api.Test;

class JobBuildIdentityTest {

  @Test
  void jarCommitAndPathArePresent() {
    assertNotNull(JobBuildIdentity.jarCommit());
    assertFalse(JobBuildIdentity.jarCommit().isBlank());
    assertNotNull(JobBuildIdentity.jarPath());
    assertFalse(JobBuildIdentity.jarPath().isBlank());
  }
}
