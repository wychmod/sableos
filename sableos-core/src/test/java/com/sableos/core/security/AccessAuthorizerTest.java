package com.sableos.core.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.core.run.RunMode;
import com.sableos.core.run.RunRecord;
import com.sableos.core.run.RunStatus;
import com.sableos.core.session.Session;
import com.sableos.core.session.SessionNotFoundException;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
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

  @Test
  @DisplayName("试跑临时会话对普通会话路由一律按不存在处理")
  void preflightSessionIsRejectedOnNormalRoutes() {
    Session session = new Session("preflight:operator:agent:1", "agent", "preflight", "operator");
    session.bindOwnership("operator", SessionVisibility.PROTECTED);
    Principal owner =
        new Principal("operator", PrincipalType.USER, java.util.Set.of(), java.util.Set.of());
    Principal globalAdmin =
        new Principal("admin", PrincipalType.ADMIN, java.util.Set.of(), java.util.Set.of());

    assertThat(authorizer.canViewSession(owner, session)).isFalse();
    assertThat(authorizer.canViewSession(globalAdmin, session)).isFalse();
    assertThatThrownBy(() -> authorizer.requireSessionAccess(owner, session, SessionAction.READ))
        .isInstanceOf(SessionNotFoundException.class);
    assertThatThrownBy(
            () -> authorizer.requireSessionAccess(globalAdmin, session, SessionAction.RUN))
        .isInstanceOf(SessionNotFoundException.class);
  }

  @Test
  @DisplayName("试跑运行只对发起人与全局管理员开放，范围管理员非属主仍 403")
  void preflightRunAccessIsOwnerOrGlobalAdminOnly() {
    RunRecord run = preflightRun("user-a");
    Principal owner =
        new Principal("user-a", PrincipalType.USER, java.util.Set.of(), java.util.Set.of());
    Principal globalAdmin =
        new Principal("admin", PrincipalType.ADMIN, java.util.Set.of(), java.util.Set.of());
    Principal scopedAdmin =
        new Principal(
            "admin-scoped", PrincipalType.ADMIN, java.util.Set.of(), java.util.Set.of("agent"));
    Principal scopedAgentAdmin =
        new Principal(
            "agent-admin",
            PrincipalType.USER,
            java.util.Set.of("AGENT_ADMIN"),
            java.util.Set.of("agent"));
    Principal otherUser =
        new Principal("user-b", PrincipalType.USER, java.util.Set.of(), java.util.Set.of());

    authorizer.requireRunAccess(owner, run, RunAction.READ);
    authorizer.requireRunAccess(globalAdmin, run, RunAction.READ);
    authorizer.requireRunAccess(globalAdmin, run, RunAction.SUBSCRIBE);
    authorizer.requireRunAccess(globalAdmin, run, RunAction.CANCEL);
    for (RunAction action : RunAction.values()) {
      assertThatThrownBy(() -> authorizer.requireRunAccess(scopedAdmin, run, action))
          .isInstanceOf(ForbiddenException.class);
      assertThatThrownBy(() -> authorizer.requireRunAccess(scopedAgentAdmin, run, action))
          .isInstanceOf(ForbiddenException.class);
      assertThatThrownBy(() -> authorizer.requireRunAccess(otherUser, run, action))
          .isInstanceOf(ForbiddenException.class);
    }
  }

  private static Session owned(String owner) {
    Session session = new Session("web:" + owner + ":agent", "agent", "web", owner);
    session.bindOwnership(owner, SessionVisibility.PROTECTED);
    return session;
  }

  private static RunRecord run(String owner) {
    return run("run_1", owner, RunMode.NORMAL);
  }

  private static RunRecord preflightRun(String owner) {
    return run("run_preflight_1", owner, RunMode.PREFLIGHT);
  }

  private static RunRecord run(String runId, String owner, RunMode mode) {
    Instant now = Instant.parse("2026-12-03T00:00:00Z");
    return new RunRecord(
        runId,
        "web:" + owner + ":agent",
        null,
        "agent",
        "web_stream",
        mode,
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
