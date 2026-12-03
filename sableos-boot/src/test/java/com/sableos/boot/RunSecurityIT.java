package com.sableos.boot;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.security.DefaultAccessAuthorizer;
import com.sableos.core.security.ForbiddenException;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalType;
import com.sableos.core.security.SessionAction;
import com.sableos.core.security.SessionVisibility;
import com.sableos.core.security.UnauthenticatedException;
import com.sableos.core.session.Session;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** 受保护会话不接受匿名和别的已认证主体。 */
@Tag("integration")
class RunSecurityIT {

  @Test
  void protectedSessionIsClosedToAnonymousAndOtherPrincipals() {
    DefaultAccessAuthorizer authorizer = new DefaultAccessAuthorizer(false);
    Session session = new Session("web:user-a:agent", "agent", "web", "user-a");
    session.bindOwnership("user-a", SessionVisibility.PROTECTED);
    org.junit.jupiter.api.Assertions.assertThrows(
        UnauthenticatedException.class,
        () -> authorizer.requireSessionAccess(Principal.ANONYMOUS, session, SessionAction.READ));
    assertThat(
            org.junit.jupiter.api.Assertions.assertThrows(
                ForbiddenException.class,
                () ->
                    authorizer.requireSessionAccess(
                        new Principal("user-b", PrincipalType.USER, Set.of(), Set.of()),
                        session,
                        SessionAction.RUN)))
        .isNotNull();
  }
}
