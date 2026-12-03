package com.sableos.core.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
import com.sableos.core.session.Session;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class AccessAuthorizerTest {

  private final DefaultAccessAuthorizer authorizer = new DefaultAccessAuthorizer(false);

  @Test
  void protectedSessionRejectsAnonymousAndOtherUsers() {
    Session session = owned("user-a");
    assertThatThrownBy(
            () -> authorizer.requireSessionAccess(Principal.ANONYMOUS, session, SessionAction.READ))
        .isInstanceOf(UnauthenticatedException.class);
    Principal other =
        new Principal("user-b", PrincipalType.USER, java.util.Set.of(), java.util.Set.of());
    assertThatThrownBy(() -> authorizer.requireSessionAccess(other, session, SessionAction.READ))
        .isInstanceOf(ForbiddenException.class);
    assertThat(authorizer.canViewSession(other, session)).isFalse();
    Principal owner =
        new Principal("user-a", PrincipalType.USER, java.util.Set.of(), java.util.Set.of());
    authorizer.requireSessionAccess(owner, session, SessionAction.RUN);
  }

  @Test
  void forgedUserIdDoesNotGrantOwnership() {
    Session session = owned("user-a");
    Principal forged =
        new Principal("user-b", PrincipalType.USER, java.util.Set.of(), java.util.Set.of());
    assertThat(authorizer.canViewSession(forged, session)).isFalse();
    RunRecord run = run("user-a");
    assertThatThrownBy(() -> authorizer.requireRunAccess(forged, run, RunAction.CANCEL))
        .isInstanceOf(ForbiddenException.class);
  }

  @Test
  void sharedConsoleSessionIsReadableByEveryAuthenticatedPrincipal() {
    Session console = new Session("admin:console:agent", "agent", "admin", "console");
    console.bindOwnership(SessionOwners.CONSOLE, SessionVisibility.PROTECTED);
    Principal userB =
        new Principal("user-b", PrincipalType.USER, java.util.Set.of(), java.util.Set.of());

    assertThat(authorizer.canViewSession(userB, console)).isTrue();
    authorizer.requireSessionAccess(userB, console, SessionAction.READ);
    authorizer.requireSessionAccess(userB, console, SessionAction.RUN);
    assertThatThrownBy(
            () -> authorizer.requireSessionAccess(Principal.ANONYMOUS, console, SessionAction.READ))
        .isInstanceOf(UnauthenticatedException.class);
  }

  @Test
  void consoleOwnershipDoesNotLeakIntoRunLevelIsolation() {
    Principal userB =
        new Principal("user-b", PrincipalType.USER, java.util.Set.of(), java.util.Set.of());
    RunRecord runStartedByA = run("user-a");

    assertThatThrownBy(() -> authorizer.requireRunAccess(userB, runStartedByA, RunAction.CANCEL))
        .isInstanceOf(ForbiddenException.class);
    assertThatThrownBy(() -> authorizer.requireRunAccess(userB, runStartedByA, RunAction.READ))
        .isInstanceOf(ForbiddenException.class);
  }

  private static Session owned(String owner) {
    Session session = new Session("web:" + owner + ":agent", "agent", "web", owner);
    session.bindOwnership(owner, SessionVisibility.PROTECTED);
    return session;
  }

  private static RunRecord run(String owner) {
    Instant now = Instant.parse("2026-12-03T00:00:00Z");
    return new RunRecord(
        "run_1",
        "web:" + owner + ":agent",
        null,
        "agent",
        "web_stream",
        RunMode.NORMAL,
        owner,
        "trace",
        RunStatus.RUNNING,
        null,
        null,
        false,
        1,
        now,
        now,
        now.plusSeconds(60),
        null,
        now);
  }
}
