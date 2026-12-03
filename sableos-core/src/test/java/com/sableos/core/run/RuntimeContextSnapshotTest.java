package com.sableos.core.run;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.profile.ProfileContext;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalContext;
import com.sableos.core.security.PrincipalType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class RuntimeContextSnapshotTest {

  @AfterEach
  void cleanup() {
    ProfileContext.clear();
    PrincipalContext.clear();
    RunContext.current();
  }

  @Test
  void restoresPreviousThreadLocals() {
    Principal original =
        new Principal("outer", PrincipalType.USER, java.util.Set.of(), java.util.Set.of());
    try (PrincipalContext.Scope ignored = PrincipalContext.open(original)) {
      RuntimeContextSnapshot captured = RuntimeContextSnapshot.capture();
      try (PrincipalContext.Scope inner =
          PrincipalContext.open(
              new Principal(
                  "inner", PrincipalType.ADMIN, java.util.Set.of("ADMIN"), java.util.Set.of()))) {
        captured.openInCurrentThread().close();
        assertThat(PrincipalContext.current().id()).isEqualTo("inner");
      }
      assertThat(PrincipalContext.current().id()).isEqualTo("outer");
    }
  }
}
